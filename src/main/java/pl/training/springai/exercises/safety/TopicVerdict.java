package pl.training.springai.exercises.safety;

/**
 * Ćwiczenie 8, krok 2: structured output klasyfikatora tematu. Zamiast jednego słowa ("SAFE") model zwraca
 * decyzję, kategorię, pewność i uzasadnienie - uzasadnienie trafia do audytu, a pewność pozwala ustawić próg.
 */
public record TopicVerdict(boolean onTopic, String category, double confidence, String reason) {
}
