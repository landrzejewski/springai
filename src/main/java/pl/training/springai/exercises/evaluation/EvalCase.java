package pl.training.springai.exercises.evaluation;

/**
 * Ćwiczenie 7: pozycja zestawu testowego (src/main/resources/kb/eval-set.json).
 *
 * @param expectedSource plik, z którego powinna pochodzić odpowiedź; null - w bazie wiedzy nie ma odpowiedzi
 */
public record EvalCase(String question, String expectedSource, String expectedAnswer) {

    public boolean answerable() {
        return expectedSource != null;
    }

}
