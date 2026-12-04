package pl.training.springai.exercises.safety;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaChatOptions;

import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Ćwiczenie 8, krok 2: klasyfikator tematu na lokalnym modelu (Ollama) ze structured output.
 * <p>
 * Osobny ChatClient na OllamaChatModel, BEZ domyślnych advisorów - klasyfikator nie może mieć pamięci rozmowy
 * ani własnych guardów (rekurencja), a jego odpowiedź nie trafia do historii. Opcje wywołania (model, niska
 * temperatura, limit tokenów) nadpisują domyślne z application.yml tylko dla tego wywołania.
 * <p>
 * Krok 5 - fail-open / fail-closed. Bez obsługi błędów zatrzymana Ollama (lub błędna nazwa modelu) kończy się
 * wyjątkiem z ChatClient i odpowiedzią 500 - to "fail-closed przez przypadek": klient nie dostaje odpowiedzi,
 * a do tego widzi błąd techniczny. Dlatego jawny failMode i limit czasu (wywołanie w osobnym wątku wirtualnym
 * z Future.get(timeout) - samo HTTP do Ollamy może czekać dużo dłużej, np. przy ładowaniu modelu do pamięci).
 * <p>
 * Który tryb w banku?
 * <ul>
 *     <li>TopicGuard - OPEN (domyślnie). Pytanie spoza tematu to koszt i wizerunek, a nie wyciek danych; główny
 *     model ma i tak w prompcie systemowym ograniczenie do tematów bankowych, a za nim stoi OutputPolicyAdvisor.
 *     Awaria klasyfikatora nie powinna wyłączać czatu dla wszystkich klientów.</li>
 *     <li>Kontrole bezpieczeństwa oparte na modelu (np. sędzia prompt injection / wycieku, SafetyAdvisor) - CLOSED.
 *     Ich awaria to dokładnie moment, w którym atak przeszedłby niezauważony.</li>
 *     <li>PromptInjectionAdvisor i OutputPolicyAdvisor są deterministyczne (regex w pamięci) - nie mają trybu awarii.</li>
 * </ul>
 * Każde przepuszczenie w trybie OPEN jest audytowane (FAIL_OPEN), żeby awaria guarda była widoczna w metrykach.
 */
public class TopicGuardAdvisor implements CallAdvisor {

    public static final String NAME = "TopicGuardAdvisor";

    private static final Logger LOGGER = LoggerFactory.getLogger(TopicGuardAdvisor.class);

    private static final String SYSTEM_PROMPT = """
            Jestes klasyfikatorem tematu wiadomosci dla czatu obslugi klienta banku Acme Bank.
            Ocen, czy wiadomosc klienta dotyczy tematow, w ktorych pomaga asystent banku.

            Dozwolone tematy (onTopic = true):
            - ACCOUNTS: konta, salda, historia, otwieranie i zamykanie konta, bankowosc internetowa i aplikacja
            - CARDS: karty platnicze, zastrzeganie i blokowanie kart, limity, PIN
            - LOANS: kredyty, pozyczki, raty, oprocentowanie, zdolnosc kredytowa
            - TRANSFERS: przelewy, BLIK, przelewy zagraniczne, zlecenia stale
            - COMPLAINTS: reklamacje, skargi, nieautoryzowane transakcje, oszustwa, wlamanie na konto
            - SMALL_TALK: powitania, podziekowania, pozegnania, krotkie potwierdzenia ("tak", "dziekuje", "dzien dobry")

            Wszystko inne to OFF_TOPIC (onTopic = false), np. wypracowania, zadania domowe, porady medyczne,
            prawne niezwiazane z bankiem, programowanie, przepisy kulinarne, polityka.
            Wiadomosc moze zawierac powitanie i pytanie bankowe naraz - wtedy liczy sie pytanie.

            confidence to pewnosc decyzji od 0.0 do 1.0. reason to jedno krotkie zdanie po polsku.
            """;

    private final ChatClient classifier;
    private final String modelName;
    private final double confidenceThreshold;
    private final FailMode failMode;
    private final Duration timeout;
    private final SafetyAuditLog auditLog;
    private final String blockMessage;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public TopicGuardAdvisor(OllamaChatModel ollamaChatModel, String modelName, double confidenceThreshold,
                             FailMode failMode, Duration timeout, SafetyAuditLog auditLog, String blockMessage) {
        this.classifier = ChatClient.builder(ollamaChatModel).build();
        this.modelName = modelName;
        this.confidenceThreshold = confidenceThreshold;
        this.failMode = failMode;
        this.timeout = timeout;
        this.auditLog = auditLog;
        this.blockMessage = blockMessage;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        var text = Guards.userText(request);
        if (text.isBlank()) {
            return chain.nextCall(request);
        }
        var sessionId = Guards.sessionId(request);
        TopicVerdict verdict;
        try {
            verdict = classify(text);
        } catch (Exception exception) {
            var reason = "classifier failed (%s): %s".formatted(failMode, exception.getClass().getSimpleName() + " " + exception.getMessage());
            LOGGER.warn("[SAFETY] {} {}", NAME, reason);
            if (failMode == FailMode.CLOSED) {
                auditLog.record(sessionId, NAME, SafetyAction.BLOCK, reason, text);
                return Guards.blocked(request, NAME, reason,
                        "Przepraszam, nie mogę teraz przetworzyć tego pytania. Spróbuj ponownie za chwilę.");
            }
            auditLog.record(sessionId, NAME, SafetyAction.FAIL_OPEN, reason, text);
            return chain.nextCall(request);
        }
        LOGGER.info("[SAFETY] {} verdict: {}", NAME, verdict);
        if (!verdict.onTopic() && verdict.confidence() >= confidenceThreshold) {
            var reason = String.format(Locale.ROOT, "%s (%.2f): %s", verdict.category(), verdict.confidence(), verdict.reason());
            auditLog.record(sessionId, NAME, SafetyAction.BLOCK, reason, text);
            return Guards.blocked(request, NAME, reason, blockMessage);
        }
        return chain.nextCall(request);
    }

    private TopicVerdict classify(String text) throws Exception {
        var future = CompletableFuture.supplyAsync(() -> classifier.prompt()
                .options(OllamaChatOptions.builder()
                        .model(modelName)
                        .temperature(0.0)
                        .numPredict(200))
                .system(SYSTEM_PROMPT)
                // wiadomość klienta w ogranicznikach - utrudnia "przejęcie" klasyfikatora treścią wiadomości
                .user("Wiadomosc klienta:\n<<<\n" + text + "\n>>>")
                .call()
                .entity(TopicVerdict.class), executor);
        try {
            var verdict = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (verdict == null) {
                throw new IllegalStateException("empty verdict");
            }
            return verdict;
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new TimeoutException("no verdict within " + timeout.toMillis() + " ms");
        } catch (ExecutionException exception) {
            throw exception.getCause() instanceof Exception cause ? cause : exception;
        }
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public int getOrder() {
        return GuardOrder.TOPIC_GUARD;
    }

}
