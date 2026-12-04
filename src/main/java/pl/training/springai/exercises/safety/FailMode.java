package pl.training.springai.exercises.safety;

/**
 * Ćwiczenie 8, krok 5: co robi guard, gdy sam zawiedzie (model niedostępny, timeout, nieparsowalna odpowiedź).
 * <ul>
 *     <li>OPEN - przepuść zapytanie. Dostępność usługi ważniejsza niż ta kontrola.</li>
 *     <li>CLOSED - zablokuj zapytanie. Kontrola ważniejsza niż dostępność.</li>
 * </ul>
 */
public enum FailMode {
    OPEN, CLOSED
}
