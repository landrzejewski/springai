package pl.training.springai.exercises.support;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.web.bind.annotation.*;
import pl.training.springai.exercises.kb.DocType;
import pl.training.springai.model.PromptRequest;
import reactor.core.publisher.Flux;

/**
 * Ćwiczenie 5: czat obsługi klienta sklepu z RAG.
 * <p>
 * Obserwacje:
 * <ul>
 *     <li>Krok 2 - z allowEmptyContext=true pytanie o pizzę trafia do modelu bez kontekstu i model podaje przepis
 *     z ogólnej wiedzy. Z allowEmptyContext=false (domyślnie) ContextualQueryAugmenter podmienia pytanie
 *     na instrukcję z support-empty-context.st i klient dostaje komunikat o przekazaniu do konsultanta.
 *     Uwaga: "pusty kontekst" oznacza, że NIC nie przekroczyło progu podobieństwa. Przy progu 0.0 zawsze coś wróci,
 *     więc wtedy odmowę musi wymusić prompt (reguła 2 w support-rag.st).</li>
 *     <li>Krok 3 - typowo dla bge-m3: przy 0.0 do kontekstu trafia topK fragmentów niezależnie od trafności,
 *     przy 0.3-0.5 zostają fragmenty związane z pytaniem, przy 0.7 zaczynają znikać poprawne fragmenty
 *     (szczególnie dla pytań potocznych i z literówkami). Wartości zależą od modelu embeddingów - trzeba je zmierzyć
 *     (Ćwiczenie 7).</li>
 *     <li>Dla chętnych (dokumenty po angielsku) - bge-m3 jest wielojęzyczny, więc polskie pytanie zwykle znajduje
 *     angielski fragment bez tłumaczenia. TranslationQueryTransformer na angielski pomaga temu jednemu dokumentowi,
 *     ale może pogorszyć wyniki dla polskich dokumentów i kosztuje dodatkowe wywołanie modelu.</li>
 * </ul>
 */
@RestController
@RequestMapping("support")
public class SupportController {

    private final SupportAssistant supportAssistant;
    private final ChatClient chatClient;
    private final PgVectorStore vectorStore;

    public SupportController(SupportAssistant supportAssistant, ChatClient chatClient, PgVectorStore vectorStore) {
        this.supportAssistant = supportAssistant;
        this.chatClient = chatClient;
        this.vectorStore = vectorStore;
    }

    @PostMapping("{sessionId}")
    public Flux<String> chat(@PathVariable String sessionId,
                             @RequestBody PromptRequest promptRequest,
                             @RequestParam(defaultValue = "" + SupportOptions.DEFAULT_TOP_K) int topK,
                             @RequestParam(defaultValue = "" + SupportOptions.DEFAULT_THRESHOLD) double threshold,
                             @RequestParam(required = false) DocType docType,
                             @RequestParam(defaultValue = "false") boolean allowEmptyContext,
                             @RequestParam(defaultValue = "true") boolean compressQuery,
                             @RequestParam(required = false) Integer maxPerSource) {
        var options = new SupportOptions(topK, threshold, docType, allowEmptyContext, compressQuery, maxPerSource);
        return supportAssistant.stream(sessionId, promptRequest.userPromptText(), options);
    }

    /**
     * Dla chętnych: odpowiedź jako {@link SupportAnswer} (structured output + RAG).
     */
    @PostMapping("{sessionId}/structured")
    public SupportAnswer structured(@PathVariable String sessionId,
                                    @RequestBody PromptRequest promptRequest,
                                    @RequestParam(required = false) DocType docType) {
        var defaults = SupportOptions.defaults();
        var options = new SupportOptions(defaults.topK(), defaults.threshold(), docType, false, true, null);
        return supportAssistant.structured(sessionId, promptRequest.userPromptText(), options);
    }

    /*
     Dla chętnych: ten sam czat na prostszym QuestionAnswerAdvisor. Brakuje w nim m.in.:
     - transformacji i rozszerzania zapytania (CompressionQueryTransformer, MultiQueryExpander), więc pytania
       uzupełniające ("A kto płaci...?") są wyszukiwane dosłownie,
     - post-processingu dokumentów i łączenia wyników z wielu retrieverów (DocumentJoiner),
     - kontroli pustego kontekstu (allowEmptyContext + emptyContextPromptTemplate) i własnego documentFormatter -
       do kontekstu trafia sam tekst, bez nazwy pliku, więc cytowanie źródeł nie działa.
     Ma natomiast filtr per zapytanie (QuestionAnswerAdvisor.FILTER_EXPRESSION) i jest prostszy w konfiguracji.
     */
    @PostMapping("{sessionId}/qa")
    public Flux<String> questionAnswer(@PathVariable String sessionId, @RequestBody PromptRequest promptRequest) {
        var advisor = QuestionAnswerAdvisor.builder(vectorStore)
                .searchRequest(SearchRequest.builder()
                        .topK(SupportOptions.DEFAULT_TOP_K)
                        .similarityThreshold(SupportOptions.DEFAULT_THRESHOLD)
                        .filterExpression(DocType.KNOWLEDGE_BASE_FILTER)
                        .build())
                .build();
        return chatClient.prompt()
                .user(promptRequest.userPromptText())
                .advisors(SessionAdvisors.session(sessionId))
                .advisors(advisor)
                .stream()
                .content();
    }

}
