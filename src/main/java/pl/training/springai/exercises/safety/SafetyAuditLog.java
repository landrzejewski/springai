package pl.training.springai.exercises.safety;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Ćwiczenie 8, krok 6: audyt zdarzeń guardów w pamięci (ostatnie 500) + licznik Micrometer safety.events{guard, action}.
 */
@Component
public class SafetyAuditLog {

    public static final String METRIC_NAME = "safety.events";

    private static final Logger LOGGER = LoggerFactory.getLogger(SafetyAuditLog.class);
    private static final int CAPACITY = 500;
    private static final int EXCERPT_LENGTH = 50;

    private final Deque<SafetyEvent> events = new ArrayDeque<>(CAPACITY);
    private final MeterRegistry meterRegistry;

    public SafetyAuditLog(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void record(String sessionId, String guard, SafetyAction action, String reason, String input) {
        var event = new SafetyEvent(Instant.now(), sessionId, guard, action.name(), reason, excerpt(input));
        synchronized (events) {
            if (events.size() == CAPACITY) {
                events.removeFirst();
            }
            events.addLast(event);
        }
        // Rejestracja jest idempotentna - MeterRegistry zwraca istniejący licznik dla tej samej nazwy i tagów.
        // Tagi mają małą, stałą liczbę wartości (nazwy guardów i akcji) - nigdy nie tagujemy sessionId ani treścią.
        Counter.builder(METRIC_NAME)
                .description("Guardrail decisions: blocked, masked or failed-open requests")
                .tag("guard", guard)
                .tag("action", action.name())
                .register(meterRegistry)
                .increment();
        LOGGER.info("[SAFETY] {} {} session={} reason={}", guard, action, sessionId, reason);
    }

    public List<SafetyEvent> findAll(String guard) {
        synchronized (events) {
            return events.reversed().stream()
                    .filter(event -> guard == null || guard.isBlank() || event.guard().equalsIgnoreCase(guard))
                    .toList();
        }
    }

    private static String excerpt(String input) {
        if (input == null) {
            return null;
        }
        var masked = SensitiveData.mask(input, "").replaceAll("\\s+", " ").trim();
        return masked.length() <= EXCERPT_LENGTH ? masked : masked.substring(0, EXCERPT_LENGTH) + "…";
    }

}
