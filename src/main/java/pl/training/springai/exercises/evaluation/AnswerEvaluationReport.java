package pl.training.springai.exercises.evaluation;

import java.util.List;

/**
 * Ćwiczenie 7: wynik oceny odpowiedzi.
 *
 * @param relevancy     odsetek pozytywnych ocen RelevancyEvaluator (pytania z odpowiedzią w bazie)
 * @param factChecking  odsetek pozytywnych ocen FactCheckingEvaluator (pytania z odpowiedzią w bazie)
 * @param refusalRate   odsetek pytań spoza bazy wiedzy, na które asystent poprawnie odmówił
 * @param failed        odpowiedzi ocenione negatywnie - do ręcznej weryfikacji
 */
public record AnswerEvaluationReport(int topK, double threshold, double relevancy, double factChecking,
                                     double refusalRate, List<AnswerEvaluation> failed, long durationMs) {
}
