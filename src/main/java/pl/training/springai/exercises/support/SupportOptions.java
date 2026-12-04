package pl.training.springai.exercises.support;

import pl.training.springai.exercises.kb.DocType;

/**
 * Ćwiczenie 5: parametry wyszukiwania i augmentacji asystenta.
 *
 * @param topK              maksymalna liczba fragmentów w kontekście
 * @param threshold         minimalne podobieństwo (0.0 - wszystko, 1.0 - tylko identyczne)
 * @param docType           opcjonalny filtr po typie dokumentu (null - cała baza wiedzy)
 * @param allowEmptyContext true - przy braku fragmentów pytanie trafia do modelu bez kontekstu (model odpowiada "z głowy")
 * @param compressQuery     true - CompressionQueryTransformer przepisuje pytanie z uwzględnieniem historii rozmowy
 * @param maxPerSource      Ćwiczenie 7 (dla chętnych): limit fragmentów z jednego pliku (null - bez limitu)
 */
public record SupportOptions(int topK, double threshold, DocType docType, boolean allowEmptyContext,
                             boolean compressQuery, Integer maxPerSource) {

    public static final int DEFAULT_TOP_K = 5;
    public static final double DEFAULT_THRESHOLD = 0.3;

    public static SupportOptions defaults() {
        return new SupportOptions(DEFAULT_TOP_K, DEFAULT_THRESHOLD, null, false, true, null);
    }

}
