package pl.training.springai.exercises.evaluation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.FactCheckingEvaluator;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.evaluation.Evaluator;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import pl.training.springai.exercises.kb.DocType;
import pl.training.springai.exercises.support.SupportAssistant;
import pl.training.springai.exercises.support.SupportOptions;
import pl.training.springai.exercises.support.SupportReply;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

import static pl.training.springai.exercises.kb.KnowledgeBaseMetadata.SOURCE;

/**
 * Ćwiczenie 7: ewaluacja RAG na dwóch poziomach - wyszukiwania (bez modelu czatu) i generacji (LLM-as-a-judge).
 */
@Service
public class RagEvaluationService {

    static final String REFUSAL_MARKER = "Przekazuję pytanie do konsultanta";

    private static final Logger LOGGER = LoggerFactory.getLogger(RagEvaluationService.class);

    private final PgVectorStore vectorStore;
    private final SupportAssistant supportAssistant;
    private final Evaluator relevancyEvaluator;
    private final Evaluator factCheckingEvaluator;
    private final List<EvalCase> evalSet;

    /*
     Sędzia (judge) dostaje "goły" ChatClient - bez pamięci sesji i bez advisorów aplikacji. Najlepiej, żeby był
     to inny, mocniejszy model niż ten, który generuje odpowiedzi (np. ChatClient na innym ChatModel albo
     z defaultOptions ustawiającymi inny model): ten sam model ma tendencję do akceptowania własnych błędów
     (self-preference bias) i powiela te same luki w rozumieniu dokumentu.

     Uwaga: oba evaluatory uznają odpowiedź za pozytywną tylko wtedy, gdy model zwróci dokładnie "yes"
     (bez kropki, bez uzasadnienia). Model, który odpowiada "Yes." albo dodaje wyjaśnienie, daje fałszywie
     negatywne oceny - to jeden z powodów, dla których negatywne oceny trzeba przejrzeć ręcznie.
     */
    public RagEvaluationService(PgVectorStore vectorStore, SupportAssistant supportAssistant, ChatModel chatModel,
                                JsonMapper jsonMapper, @Value("classpath:kb/eval-set.json") Resource evalSet) {
        this.vectorStore = vectorStore;
        this.supportAssistant = supportAssistant;
        this.relevancyEvaluator = RelevancyEvaluator.builder()
                .chatClientBuilder(ChatClient.builder(chatModel))
                .build();
        this.factCheckingEvaluator = FactCheckingEvaluator.builder(ChatClient.builder(chatModel)).build();
        this.evalSet = load(jsonMapper, evalSet);
    }

    private static List<EvalCase> load(JsonMapper jsonMapper, Resource resource) {
        try (var inputStream = resource.getInputStream()) {
            return jsonMapper.readValue(inputStream, new TypeReference<List<EvalCase>>() {
            });
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public List<EvalCase> evalSet() {
        return evalSet;
    }

    // ---------------------------------------------------------------- retrieval (krok 2)

    public RetrievalEvaluationReport evaluateRetrieval(int topK, double threshold) {
        var misses = new ArrayList<RetrievalMiss>();
        var noAnswerWithResults = new ArrayList<RetrievalMiss>();
        var hits = 0;
        for (var evalCase : evalSet) {
            var sources = search(evalCase.question(), topK, threshold).stream()
                    .map(document -> Objects.toString(document.getMetadata().get(SOURCE)))
                    .toList();
            var miss = new RetrievalMiss(evalCase.question(), evalCase.expectedSource(), sources);
            if (!evalCase.answerable()) {
                if (!sources.isEmpty()) {
                    noAnswerWithResults.add(miss);
                }
            } else if (sources.contains(evalCase.expectedSource())) {
                hits++;
            } else {
                misses.add(miss);
            }
        }
        var answerable = count(EvalCase::answerable);
        var noAnswer = evalSet.size() - answerable;
        return new RetrievalEvaluationReport(topK, threshold, ratio(hits, answerable), answerable, misses,
                noAnswer, noAnswer - noAnswerWithResults.size(), noAnswerWithResults);
    }

    private List<Document> search(String question, int topK, double threshold) {
        return vectorStore.similaritySearch(SearchRequest.builder()
                .query(question)
                .topK(topK)
                .similarityThreshold(threshold)
                .filterExpression(DocType.KNOWLEDGE_BASE_FILTER)
                .build());
    }

    // ---------------------------------------------------------------- answers (krok 3)

    public AnswerEvaluationReport evaluateAnswers(SupportOptions options) {
        var start = System.currentTimeMillis();
        var evaluations = evalSet.stream()
                .map(evalCase -> evaluate(evalCase, options))
                .toList();
        var answerable = evaluations.stream().filter(evaluation -> evaluation.expectedAnswer() != null).toList();
        var unanswerable = evaluations.stream().filter(evaluation -> evaluation.expectedAnswer() == null).toList();
        return new AnswerEvaluationReport(
                options.topK(),
                options.threshold(),
                ratio(answerable.stream().filter(AnswerEvaluation::relevant).count(), answerable.size()),
                ratio(answerable.stream().filter(AnswerEvaluation::grounded).count(), answerable.size()),
                ratio(unanswerable.stream().filter(AnswerEvaluation::refused).count(), unanswerable.size()),
                evaluations.stream().filter(Predicate.not(AnswerEvaluation::passed)).toList(),
                System.currentTimeMillis() - start);
    }

    private AnswerEvaluation evaluate(EvalCase evalCase, SupportOptions options) {
        // każde pytanie w osobnej sesji - historia poprzednich pytań nie może wpływać na wynik
        SupportReply reply = supportAssistant.call("eval-" + UUID.randomUUID(), evalCase.question(), options);
        var answer = Objects.requireNonNullElse(reply.answer(), "");
        var refused = answer.contains(REFUSAL_MARKER);
        var sources = reply.documents().stream()
                .map(document -> Objects.toString(document.getMetadata().get(SOURCE)))
                .distinct()
                .toList();
        if (!evalCase.answerable()) {
            return new AnswerEvaluation(evalCase.question(), null, answer, sources, false, false, refused, refused);
        }
        // pusty kontekst = nie ma czego oceniać; odpowiedź i tak jest błędna, bo pytanie ma odpowiedź w bazie
        var relevant = !reply.documents().isEmpty() && relevancyEvaluator
                .evaluate(new EvaluationRequest(evalCase.question(), reply.documents(), answer))
                .isPass();
        var grounded = !reply.documents().isEmpty() && factCheckingEvaluator
                .evaluate(new EvaluationRequest(reply.documents(), answer))
                .isPass();
        LOGGER.info("[EVAL] {} -> relevant={}, grounded={}, refused={}", evalCase.question(), relevant, grounded, refused);
        return new AnswerEvaluation(evalCase.question(), evalCase.expectedAnswer(), answer, sources,
                relevant, grounded, refused, relevant && grounded && !refused);
    }

    // ---------------------------------------------------------------- helpers

    private int count(Predicate<EvalCase> predicate) {
        return (int) evalSet.stream().filter(predicate).count();
    }

    private static double ratio(long value, long total) {
        return total == 0 ? 0 : Math.round(100.0 * value / total) / 100.0;
    }

}
