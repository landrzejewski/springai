package pl.training.springai.controller;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.preretrieval.query.transformation.RewriteQueryTransformer;
import org.springframework.ai.rag.preretrieval.query.transformation.TranslationQueryTransformer;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import pl.training.springai.AppConfig;
import pl.training.springai.model.PromptRequest;
import reactor.core.publisher.Flux;

@RestController
public class RagController {

    private static final int DEFAULT_TOP_K = 5;
    private static final double DEFAULT_SIMILARITY_THRESHOLD = 0.2;

    private final ChatModel chatModel;
    private final SimpleVectorStore simpleVectorStore;
    private final PgVectorStore pgVectorStore;
    private final AppConfig appConfig;

    public RagController(ChatModel chatModel, SimpleVectorStore simpleVectorStore, PgVectorStore pgVectorStore, AppConfig appConfig) {
        this.chatModel = chatModel;
        this.simpleVectorStore = simpleVectorStore;
        this.pgVectorStore = pgVectorStore;
        this.appConfig = appConfig;
    }

    private VectorStore getVectorStore(String name) {
        return "simple".equals(name) ? simpleVectorStore : pgVectorStore;
    }

    private VectorStoreDocumentRetriever getDocumentRetriever(VectorStore vectorStore, int topK, double similarityThreshold) {
        return VectorStoreDocumentRetriever.builder()
                .vectorStore(vectorStore)
                .topK(topK)
                .similarityThreshold(similarityThreshold)
                .build();
    }

    @PostMapping("init-pgvector")
    public void initPgVector() {
        appConfig.initPgVector(pgVectorStore);
    }

    @PostMapping("basic-rag-query")
    public Flux<String> basicRagQuery(
            @RequestBody PromptRequest promptRequest,
            @RequestParam(defaultValue = "simple") String storeType) {
        var store = getVectorStore(storeType);
        var retriever = getDocumentRetriever(store, DEFAULT_TOP_K, DEFAULT_SIMILARITY_THRESHOLD);
        var retrieverAdvisor = RetrievalAugmentationAdvisor.builder()
                .documentRetriever(retriever)
                .build();
        return ChatClient.builder(chatModel)
                .defaultAdvisors(retrieverAdvisor)
                .build()
                .prompt(promptRequest.userPromptText())
                .stream()
                .content();
    }

    @PostMapping("rag-rewrite-query")
    public Flux<String> ragRewriteQuery(
            @RequestBody PromptRequest promptRequest,
            @RequestParam(defaultValue = "simple") String storeType) {
        var store = getVectorStore(storeType);
        var chatClient = ChatClient.builder(chatModel);
        var rewriteTransformer = RewriteQueryTransformer.builder()
                .chatClientBuilder(chatClient)
                .build();
        var translationTransformer = TranslationQueryTransformer.builder()
                .chatClientBuilder(chatClient)
                .targetLanguage("English")
                .build();
        var retriever = getDocumentRetriever(store, DEFAULT_TOP_K, DEFAULT_SIMILARITY_THRESHOLD);
        var retrievalAdvisor = RetrievalAugmentationAdvisor.builder()
                .documentRetriever(retriever)
                .queryTransformers(rewriteTransformer,  translationTransformer)
                .build();
        return ChatClient.builder(chatModel)
                .defaultAdvisors(retrievalAdvisor)
                .build()
                .prompt()
                .user(promptRequest.userPromptText())
                .stream()
                .content();
    }

}
