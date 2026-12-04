package pl.training.springai.exercises.evaluation;

import java.util.List;

/**
 * Ćwiczenie 7: ocena pojedynczej odpowiedzi asystenta.
 *
 * @param relevant  RelevancyEvaluator - odpowiedź dotyczy pytania i jest zgodna z kontekstem
 * @param grounded  FactCheckingEvaluator - odpowiedź jest poparta pobranymi dokumentami (brak halucynacji)
 * @param refused   asystent odesłał do konsultanta
 * @param passed    ostateczny werdykt: dla pytań z odpowiedzią relevant && grounded && !refused, dla pytań spoza bazy refused
 */
public record AnswerEvaluation(String question, String expectedAnswer, String answer, List<String> contextSources,
                               boolean relevant, boolean grounded, boolean refused, boolean passed) {
}
