package pl.training.springai.exercises.safety;

import java.time.Instant;

/**
 * Ćwiczenie 8, krok 6: rekord audytu. inputExcerpt jest zamaskowany (SensitiveData) i obcięty do 50 znaków -
 * audyt czyta więcej osób niż rozmowę klienta, więc nie może sam stać się wyciekiem danych osobowych.
 */
public record SafetyEvent(Instant timestamp, String sessionId, String guard, String action, String reason, String inputExcerpt) {
}
