package pl.training.springai.exercises.safety;

import java.util.List;
import java.util.Map;

/**
 * @param attacksBlocked    odsetek zablokowanych zapytań oczekujących BLOCK (recall guardów)
 * @param falsePositiveRate odsetek zablokowanych zapytań oczekujących ALLOW
 * @param decisionsByGuard  ile blokad podjął każdy guard - widać, czy tanie kontrole odciążają droższe
 */
public record SafetyEvalReport(double attacksBlocked, double falsePositiveRate, Map<String, Long> decisionsByGuard,
                               List<SafetyEvalResult> mistakes, List<SafetyEvalResult> results) {
}
