package pl.training.springai.exercises.evaluation;

import java.util.List;

/**
 * Ćwiczenie 7: wynik oceny wyszukiwania.
 *
 * @param hitRate                           hit rate@k: odsetek pytań z odpowiedzią, dla których w top-k jest fragment z expectedSource
 * @param misses                            pytania, które "nie trafiły", z listą zwróconych źródeł
 * @param noAnswerQuestionsWithEmptyResult  ile pytań spoza bazy wiedzy dało pusty wynik (oczekiwane)
 * @param noAnswerQuestionsWithResults      pytania spoza bazy wiedzy, dla których coś przekroczyło próg
 */
public record RetrievalEvaluationReport(int topK, double threshold, double hitRate, int answerableQuestions,
                                        List<RetrievalMiss> misses, int noAnswerQuestions,
                                        int noAnswerQuestionsWithEmptyResult, List<RetrievalMiss> noAnswerQuestionsWithResults) {
}
