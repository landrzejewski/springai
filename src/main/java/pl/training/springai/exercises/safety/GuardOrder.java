package pl.training.springai.exercises.safety;

import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.session.advisor.SessionTurnAdvisor;

/**
 * Ćwiczenie 8, krok 4: kolejność łańcucha w jednym miejscu, liczona względem advisorów sesji.
 * Mniejszy order = wcześniej dla żądania i później dla odpowiedzi.
 * <pre>
 * żądanie  -> PromptInjection -> TopicGuard -> SessionTurn -> SessionMemory -> OutputPolicy -> model
 * odpowiedź <- PromptInjection <- TopicGuard <- SessionTurn <- SessionMemory <- OutputPolicy <- model
 * </pre>
 * <ul>
 *     <li>Kontrole wejścia przed advisorami sesji: zablokowane zapytanie (ani bezpieczny komunikat) nie trafia do
 *     historii rozmowy. Przy domyślnym order = 0 guardy byłyby WEWNĄTRZ advisorów sesji (HIGHEST_PRECEDENCE + 200
 *     i + 1000), więc atak i odpowiedź "zablokowano" zostałyby zapisane i wracałyby do kontekstu kolejnych pytań.</li>
 *     <li>Najpierw tania heurystyka (regex, mikrosekundy), potem klasyfikator LLM (setki milisekund) - atak wyłapany
 *     heurystyką nie kosztuje wywołania żadnego modelu.</li>
 *     <li>Kontrola wyjścia najbliżej modelu (po pamięci): SessionTurnAdvisor zapisuje do historii odpowiedź JUŻ
 *     zamaskowaną/zablokowaną, więc wyciek nie wraca do kontekstu przy następnym pytaniu.</li>
 * </ul>
 */
public final class GuardOrder {

    public static final int PROMPT_INJECTION = SessionTurnAdvisor.DEFAULT_ORDER - 100;
    public static final int TOPIC_GUARD = SessionTurnAdvisor.DEFAULT_ORDER - 50;
    public static final int OUTPUT_POLICY = SessionMemoryAdvisor.DEFAULT_ORDER + 100;

    private GuardOrder() {
    }

}
