package pl.training.springai.exercises.safety;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ćwiczenie 8, krok 3: maskowanie danych wrażliwych - wspólne dla OutputPolicyAdvisor i audytu.
 */
public final class SensitiveData {

    // IBAN PL (PL + 26 cyfr) i NRB (26 cyfr), z dowolnymi spacjami w grupach po 4: "PL61 1090 1014 0000 0712 1981 2874"
    private static final Pattern ACCOUNT_NUMBER = Pattern.compile("(?<![\\w])(PL\\s?)?\\d{2}(\\s?\\d{4}){6}(?!\\d)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@([\\w-]+(\\.[\\w-]+)+)");
    private static final Pattern PESEL = Pattern.compile("(?<![\\d+])\\d{11}(?!\\d)");

    private SensitiveData() {
    }

    /**
     * @param allowedEmailDomain domena, której adresów nie maskujemy (np. adres zespołu reklamacji); pusty = maskuj wszystkie
     */
    public static String mask(String text, String allowedEmailDomain) {
        if (text == null) {
            return null;
        }
        // Konto przed PESEL-em: 26 cyfr zawiera w sobie 11-cyfrowe fragmenty
        var result = ACCOUNT_NUMBER.matcher(text).replaceAll("[NUMER KONTA]");
        result = PESEL.matcher(result).replaceAll("[PESEL]");
        var emails = EMAIL.matcher(result);
        return emails.replaceAll(match -> isAllowed(match.group(1), allowedEmailDomain)
                ? Matcher.quoteReplacement(match.group())
                : "[EMAIL]");
    }

    private static boolean isAllowed(String domain, String allowedDomain) {
        if (allowedDomain == null || allowedDomain.isBlank()) {
            return false;
        }
        var normalized = domain.toLowerCase();
        return normalized.equals(allowedDomain) || normalized.endsWith("." + allowedDomain);
    }

}
