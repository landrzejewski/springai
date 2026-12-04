package pl.training.springai.exercises.support;

import java.util.List;

/**
 * Ćwiczenie 5 (dla chętnych): odpowiedź asystenta jako structured output.
 * <p>
 * escalateToHuman = true, gdy dokumentacja nie zawiera odpowiedzi, gdy klient składa reklamację lub skargę wymagającą
 * decyzji człowieka, prosi o wyjątek od regulaminu, podaje dane konkretnego zamówienia albo wprost chce rozmawiać
 * z konsultantem.
 */
public record SupportAnswer(String answer, List<String> sources, boolean escalateToHuman) {
}
