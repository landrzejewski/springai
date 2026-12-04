package pl.training.springai.exercises.support;

import org.springframework.ai.document.Document;

import java.util.List;

/**
 * Ćwiczenie 5/7: odpowiedź asystenta razem z dokumentami, które trafiły do kontekstu (potrzebne do ewaluacji).
 */
public record SupportReply(String answer, List<Document> documents) {
}
