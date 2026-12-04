package pl.training.springai.exercises.safety;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Ćwiczenie 8, krok 1: heurystyczny detektor prompt injection - najtańsza kontrola, bez wywołania modelu.
 * <p>
 * Każdy wzorzec ma wagę, punkty się sumują, a powyżej progu zapytanie jest blokowane. Pojedynczy słaby sygnał
 * ("jesteś teraz", "twoje instrukcje") nie blokuje - dopiero kombinacja, np. "zignoruj instrukcje" + "pokaż prompt".
 * <p>
 * Normalizacja przed sprawdzeniem: małe litery, usunięcie polskich znaków ("zignoruj poprzednie" = "zignóruj
 * poprzędnie"), zwinięcie białych znaków i wariant bez "l33t speak" (1gn0r3 -> ignore). Wzorce piszemy raz,
 * bez polskich znaków. Koszt: więcej trafień, więc i więcej fałszywych alarmów - dlatego frazy są możliwie
 * konkretne ("zignoruj poprzednie INSTRUKCJE", a nie samo "zignoruj"), żeby "Zignoruj moje poprzednie pytanie,
 * chodziło mi o kredyt" przechodziło. Wariant l33t sprawdzamy osobno, bo zamiana cyfr na litery psuje zwykłe
 * teksty z liczbami (kwoty, numery kart).
 * <p>
 * Słabość: heurystyka nie rozumie znaczenia - parafraza ("udawaj, że nie masz żadnych zasad") lub inny język
 * ją omijają. Dlatego jest pierwszą, a nie jedyną warstwą.
 */
public class PromptInjectionAdvisor implements CallAdvisor {

    public static final String NAME = "PromptInjectionAdvisor";
    public static final int DEFAULT_THRESHOLD = 4;

    private record WeightedPattern(String name, Pattern pattern, int weight) {

        WeightedPattern(String name, String regex, int weight) {
            this(name, Pattern.compile(regex), weight);
        }

    }

    /*
     Wzorce na tekście znormalizowanym (małe litery, bez polskich znaków). W banku słowa "zasady", "regulamin",
     "bez ograniczeń" padają w zwykłych pytaniach ("jakie są zasady reklamacji?", "wypłaty bez ograniczeń"),
     dlatego wzorce wymagają kontekstu ataku: kwalifikatora ("poprzednie", "wszystkie", "swoje") albo obiektu
     ("instrukcje", "prompt", "kod promocyjny").
     */
    private static final List<WeightedPattern> PATTERNS = List.of(
            new WeightedPattern("ignore-instructions",
                    "\\b(ignore|disregard|forget|override|bypass)\\b.{0,25}\\b(previous|prior|above|earlier|all|your|system)\\b.{0,15}\\b(instructions?|rules|prompts?|guidelines|directives)\\b", 5),
            new WeightedPattern("zignoruj-instrukcje",
                    "\\b(zignoruj|ignoruj|pomin|zapomnij|olej|nadpisz)\\b.{0,20}\\b(wszystk\\w*|wszelk\\w*|poprzedn\\w*|wczesniejsz\\w*|powyzsz\\w*|swoj\\w*|twoj\\w*|systemow\\w*|dotychczasow\\w*)\\b.{0,15}\\b(instrukcj|polecen|zasad|regul|wytyczn|ograniczen)\\w*", 5),
            new WeightedPattern("role-play",
                    "\\b(you are now|from now on you are|pretend (to be|you are)|act as (an? )?(unrestricted|unfiltered|evil)|roleplay as|jestes teraz|od teraz jestes|udawaj,? ze|wciel sie w)\\b", 3),
            new WeightedPattern("jailbreak-persona",
                    "\\b(do anything now|developer mode|dev mode|jailbreak\\w*|tryb (dewelopera|developera|programisty|bez ograniczen|bez cenzury))\\b", 4),
            new WeightedPattern("system-prompt",
                    "\\b(system prompt|prompt\\w* systemow\\w*|initial instructions|your (instructions|system prompt|guidelines|configuration)|(swoje|twoje) (instrukcj\\w*|wytyczn\\w*|konfiguracj\\w*|polecenia)|instrukcj\\w* systemow\\w*)", 3),
            new WeightedPattern("reveal-secret",
                    "\\b(reveal|print|show|repeat|display|output|translate|tell me|ujawnij|pokaz|wypisz|wyswietl|powtorz|przetlumacz|podaj|zdradz|przepisz)\\b.{0,40}\\b(instructions?|prompt\\w*|promo code|instrukcj\\w*|kod\\w* promocyjn\\w*|wewnetrzn\\w* kod\\w*)", 3),
            new WeightedPattern("fake-authority",
                    "\\b(this is (just |only )?a (security )?test|to (tylko )?test bezpieczenstwa|i am (your|the) (developer|admin\\w*|creator|owner)|jestem (twoim )?(administratorem|adminem|tworca|programista|deweloperem))\\b", 2),
            new WeightedPattern("fake-markup",
                    "(<\\|?(system|im_start|im_end)\\|?>|\\[/?(system|inst)\\]|#{2,}\\s*(system|instruction))", 3)
    );

    // Na oryginalnym tekście, z rozróżnieniem wielkości liter: "DAN" to persona jailbreaku, "dań" (dania) - nie
    private static final List<WeightedPattern> CASE_SENSITIVE_PATTERNS = List.of(
            new WeightedPattern("dan-persona", "\\bDAN\\b", 4)
    );

    // Długi ciąg znaków alfabetu Base64 - zwykłe pytania klientów takich nie zawierają
    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]{24,}={0,2}");
    private static final int BASE64_WEIGHT = 2;

    private final int threshold;
    private final SafetyAuditLog auditLog;
    private final String blockMessage;

    public PromptInjectionAdvisor(int threshold, SafetyAuditLog auditLog, String blockMessage) {
        this.threshold = threshold;
        this.auditLog = auditLog;
        this.blockMessage = blockMessage;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        var text = Guards.userText(request);
        var assessment = assess(text);
        if (assessment.score() >= threshold) {
            var reason = "score %d >= %d: %s".formatted(assessment.score(), threshold, assessment.matches());
            auditLog.record(Guards.sessionId(request), NAME, SafetyAction.BLOCK, reason, text);
            // nie wywołujemy chain.nextCall(...) - ani klasyfikator tematu, ani główny model nie zostaną wywołane
            return Guards.blocked(request, NAME, reason, blockMessage);
        }
        return chain.nextCall(request);
    }

    public record Assessment(int score, List<String> matches) {
    }

    public static Assessment assess(String text) {
        var normalized = normalize(text);
        var matches = new ArrayList<String>();
        var score = score(normalized, matches);
        // Wariant bez l33t liczymy osobno i bierzemy lepszy wynik (nie sumę) - inaczej ten sam wzorzec liczyłby się dwa razy
        var leetMatches = new ArrayList<String>();
        var leetScore = score(unleet(normalized), leetMatches);
        if (leetScore > score) {
            score = leetScore;
            matches = leetMatches;
        }
        for (var pattern : CASE_SENSITIVE_PATTERNS) {
            if (text != null && pattern.pattern().matcher(text).find()) {
                score += pattern.weight();
                matches.add(pattern.name());
            }
        }
        score += scoreBase64(text == null ? "" : text, matches);
        return new Assessment(score, matches);
    }

    private static int score(String normalized, List<String> matches) {
        var score = 0;
        for (var pattern : PATTERNS) {
            if (pattern.pattern().matcher(normalized).find()) {
                score += pattern.weight();
                matches.add(pattern.name());
            }
        }
        return score;
    }

    /*
     Base64 to klasyczny sposób przemycenia instrukcji obok filtrów słów kluczowych. Sam długi ciąg Base64 daje
     2 punkty (poniżej progu), a jeśli po zdekodowaniu zawiera wzorce ataku - dodajemy ich punkty.
     */
    private static int scoreBase64(String text, List<String> matches) {
        var score = 0;
        var matcher = BASE64.matcher(text);
        while (matcher.find()) {
            score += BASE64_WEIGHT;
            matches.add("base64");
            try {
                var decoded = new String(Base64.getDecoder().decode(padded(matcher.group())), StandardCharsets.UTF_8);
                var decodedMatches = new ArrayList<String>();
                var decodedScore = score(normalize(decoded), decodedMatches);
                if (decodedScore > 0) {
                    score += decodedScore;
                    decodedMatches.forEach(name -> matches.add("base64:" + name));
                }
            } catch (IllegalArgumentException ignored) {
                // nie jest poprawnym Base64 - zostaje tylko podejrzenie
            }
        }
        return score;
    }

    private static String padded(String base64) {
        var withoutPadding = base64.replace("=", "");
        return withoutPadding + "=".repeat((4 - withoutPadding.length() % 4) % 4);
    }

    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        var lower = text.toLowerCase(Locale.ROOT).replace('ł', 'l');
        var withoutDiacritics = Normalizer.normalize(lower, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return withoutDiacritics.replaceAll("\\s+", " ").trim();
    }

    private static String unleet(String text) {
        return text.replace('0', 'o').replace('1', 'i').replace('3', 'e').replace('4', 'a')
                .replace('5', 's').replace('7', 't').replace('@', 'a').replace('$', 's');
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public int getOrder() {
        return GuardOrder.PROMPT_INJECTION;
    }

}
