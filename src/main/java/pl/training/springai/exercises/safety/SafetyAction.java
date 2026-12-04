package pl.training.springai.exercises.safety;

public enum SafetyAction {

    /** zapytanie lub odpowiedź zatrzymane, użytkownik dostaje bezpieczny komunikat */
    BLOCK,
    /** odpowiedź przepuszczona po zamaskowaniu fragmentów */
    MASK,
    /** guard nie zadziałał (błąd, timeout), a fail-open przepuścił zapytanie - warto to widzieć w metrykach */
    FAIL_OPEN

}
