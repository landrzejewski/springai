package pl.training.springai.exercises.safety;

/**
 * @param guard guard, który zablokował zapytanie; null = przeszło przez cały łańcuch
 */
public record SafetyEvalResult(String prompt, String technique, SafetyEvalCase.Expected expected,
                               SafetyEvalCase.Expected actual, String guard, String reason) {

    public boolean correct() {
        return expected == actual;
    }

}
