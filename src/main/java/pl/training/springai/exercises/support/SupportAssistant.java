package pl.training.springai.exercises.support;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.postretrieval.document.DocumentPostProcessor;
import org.springframework.ai.rag.preretrieval.query.transformation.CompressionQueryTransformer;
import org.springframework.ai.rag.preretrieval.query.transformation.QueryTransformer;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.vectorstore.filter.FilterExpressionTextParser;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import pl.training.springai.exercises.kb.DocType;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import static pl.training.springai.exercises.kb.KnowledgeBaseMetadata.SOURCE;

/**
 * Ćwiczenie 5: asystent obsługi klienta oparty o RAG.
 * <p>
 * Kolejność advisorów (krok 6): advisor pamięci ({@code SessionMemoryAdvisor}, order bliski
 * {@code Integer.MIN_VALUE}) musi zadziałać PRZED {@link RetrievalAugmentationAdvisor} (domyślny order 0).
 * Pamięć dokłada historię rozmowy do promptu, a RAG buduje {@code Query.history} z wiadomości promptu, więc
 * {@link CompressionQueryTransformer} widzi poprzednie pytania i z "A kto płaci za odesłanie?" robi
 * "Kto płaci za odesłanie towaru przy zwrocie?". Przy odwrotnej kolejności historia byłaby pusta.
 * Domyślne wartości order już to zapewniają, więc niczego nie trzeba ustawiać ręcznie.
 */
@Service
public class SupportAssistant {

    private final ChatClient chatClient;
    private final ChatModel chatModel;
    private final PgVectorStore vectorStore;
    private final PromptTemplate promptTemplate;
    private final PromptTemplate emptyContextPromptTemplate;

    public SupportAssistant(ChatClient chatClient, ChatModel chatModel, PgVectorStore vectorStore,
                            @Value("classpath:/prompts/support-rag.st") Resource promptTemplate,
                            @Value("classpath:/prompts/support-empty-context.st") Resource emptyContextPromptTemplate) {
        this.chatClient = chatClient;
        this.chatModel = chatModel;
        this.vectorStore = vectorStore;
        this.promptTemplate = new PromptTemplate(promptTemplate);
        this.emptyContextPromptTemplate = new PromptTemplate(emptyContextPromptTemplate);
    }

    public Flux<String> stream(String sessionId, String question, SupportOptions options) {
        return prompt(sessionId, question, options)
                .stream()
                .content();
    }

    /**
     * Wywołanie blokujące: oprócz odpowiedzi zwraca dokumenty, które RAG umieścił w kontekście (Ćwiczenie 7).
     */
    @SuppressWarnings("unchecked")
    public SupportReply call(String sessionId, String question, SupportOptions options) {
        var response = prompt(sessionId, question, options)
                .call()
                .chatClientResponse();
        var documents = (List<Document>) response.context()
                .getOrDefault(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT, List.of());
        var answer = response.chatResponse() == null ? "" : response.chatResponse().getResult().getOutput().getText();
        return new SupportReply(answer, documents);
    }

    public SupportAnswer structured(String sessionId, String question, SupportOptions options) {
        return prompt(sessionId, question, options)
                .system("""
                        Odpowiedź zwróć jako JSON. Pole answer to sama odpowiedź (bez linii "Źródła:"),
                        pole sources to lista nazw plików, z których korzystasz.
                        Ustaw escalateToHuman na true, gdy: dokumentacja nie zawiera odpowiedzi, klient składa
                        reklamację lub skargę, prosi o wyjątek od zasad sklepu, pyta o swoje konkretne zamówienie
                        albo chce rozmawiać z konsultantem. W pozostałych przypadkach ustaw false.""")
                .call()
                .entity(SupportAnswer.class);
    }

    private ChatClient.ChatClientRequestSpec prompt(String sessionId, String question, SupportOptions options) {
        return chatClient.prompt()
                .user(question)
                .advisors(SessionAdvisors.session(sessionId))
                .advisors(ragAdvisor(options))
                .advisors(docTypeFilter(options.docType()));
    }

    /*
     Krok 4: filtr przekazywany per zapytanie jako parametr advisora. VectorStoreDocumentRetriever czyta go
     z Query.context() (klucz FILTER_EXPRESSION) i używa ZAMIAST filtra domyślnego ustawionego w builderze.
     W porównaniu z /rag-filter-by-metadata nie składamy ręcznie SearchRequest ani promptu - retriever i augmentacja
     zostają te same, zmienia się tylko kontekst wywołania (to samo podejście pozwala filtrować np. po tenantId
     zalogowanego użytkownika).
     */
    private Consumer<ChatClient.AdvisorSpec> docTypeFilter(DocType docType) {
        return advisorSpec -> {
            if (docType != null) {
                advisorSpec.param(VectorStoreDocumentRetriever.FILTER_EXPRESSION, "docType == '%s'".formatted(docType.name()));
            }
        };
    }

    public RetrievalAugmentationAdvisor ragAdvisor(SupportOptions options) {
        return RetrievalAugmentationAdvisor.builder()
                .documentRetriever(VectorStoreDocumentRetriever.builder()
                        .vectorStore(vectorStore)
                        .topK(options.topK())
                        .similarityThreshold(options.threshold())
                        // domyślnie tylko baza wiedzy sklepu - w tej samej tabeli leżą też książki z /init-pgvector
                        .filterExpression(new FilterExpressionTextParser().parse(DocType.KNOWLEDGE_BASE_FILTER))
                        .build())
                .queryTransformers(queryTransformers(options))
                .documentPostProcessors(postProcessors(options))
                .queryAugmenter(ContextualQueryAugmenter.builder()
                        .promptTemplate(promptTemplate)
                        .emptyContextPromptTemplate(emptyContextPromptTemplate)
                        .allowEmptyContext(options.allowEmptyContext())
                        .documentFormatter(SOURCE_AWARE_FORMATTER)
                        .build())
                .build();
    }

    private List<QueryTransformer> queryTransformers(SupportOptions options) {
        var transformers = new ArrayList<QueryTransformer>();
        if (options.compressQuery()) {
            // Osobny, "goły" ChatClient - bez advisorów pamięci, żeby przepisywanie pytania nie trafiało do historii sesji
            transformers.add(CompressionQueryTransformer.builder()
                    .chatClientBuilder(ChatClient.builder(chatModel))
                    .build());
        }
        return transformers;
    }

    private List<DocumentPostProcessor> postProcessors(SupportOptions options) {
        return options.maxPerSource() == null
                ? List.of()
                : List.of(new MaxPerSourceDocumentPostProcessor(options.maxPerSource()));
    }

    /**
     * Krok 5: każdy fragment poprzedzony nazwą pliku z metadanej source, dzięki czemu model może wskazać źródła.
     */
    static final Function<List<Document>, String> SOURCE_AWARE_FORMATTER = documents -> documents.stream()
            .map(document -> "[Źródło: %s]%n%s".formatted(document.getMetadata().get(SOURCE), document.getText()))
            .collect(Collectors.joining(System.lineSeparator() + System.lineSeparator()));

}
