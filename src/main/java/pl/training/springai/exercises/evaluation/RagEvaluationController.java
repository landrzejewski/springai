package pl.training.springai.exercises.evaluation;

import org.springframework.web.bind.annotation.*;
import pl.training.springai.exercises.support.SupportOptions;

/**
 * Ćwiczenie 7: endpointy ewaluacji RAG.
 * <p>
 * Eksperyment (krok 4) - przed każdym wierszem tabeli: {@code POST /kb/ingest?chunkSize=...}
 * (ingest zastępuje poprzednią wersję plików, więc w bazie nie zostają fragmenty starego rozmiaru).
 * <p>
 * Wnioski (krok 5):
 * <ul>
 *     <li><b>Inny / mocniejszy model jako sędzia</b> - model oceniający własne odpowiedzi ma te same "ślepe plamki"
 *     i tendencję do akceptowania swojego stylu (self-preference bias). Ocena binarna (yes/no) jest też trudniejsza
 *     dla słabszych modeli niż generowanie odpowiedzi.</li>
 *     <li><b>Zaufanie do oceny</b> - ocena modelu to szum z tendencją, a nie prawda: przy ręcznej weryfikacji
 *     negatywnych ocen część okazuje się fałszywie negatywna (np. sędzia odpowiada "Yes." zamiast "yes",
 *     odpowiedź zawiera linię "Źródła:", której nie ma w dokumentach, albo odmowa odpowiedzi jest uznana
 *     za nieistotną). Dlatego liczby porównujemy względnie (konfiguracja A vs B na tym samym zestawie),
 *     a nie traktujemy ich jako absolutnej jakości.</li>
 *     <li><b>CI</b> - ewaluację wyszukiwania (hitRate) da się uruchamiać przy każdej zmianie: embeddingi są
 *     deterministyczne, więc wynik jest powtarzalny. Ewaluację odpowiedzi warto uruchamiać rzadziej (nightly),
 *     z temperature 0, kilkukrotnie i z progiem z marginesem (np. średnia z 3 przebiegów &gt;= 0.8),
 *     a wynik porównywać z poprzednim przebiegiem zamiast z wartością idealną. Test powinien mieć osobny tag
 *     i nie blokować buildu bez dostępu do modelu (zobacz RagEvaluationTests).</li>
 *     <li><b>hitRate vs jakość odpowiedzi</b> - najwyższy hitRate zwykle daje duże topK i niski próg, ale wtedy
 *     do kontekstu wpada dużo szumu, a pytania spoza bazy przestają mieć pusty kontekst. Najlepsze odpowiedzi daje
 *     zwykle konfiguracja "środkowa" (chunkSize ~300, topK 5, próg 0.3).</li>
 * </ul>
 */
@RestController
@RequestMapping("kb/eval")
public class RagEvaluationController {

    private final RagEvaluationService evaluationService;

    public RagEvaluationController(RagEvaluationService evaluationService) {
        this.evaluationService = evaluationService;
    }

    @PostMapping("retrieval")
    public RetrievalEvaluationReport retrieval(@RequestParam(defaultValue = "5") int topK,
                                               @RequestParam(defaultValue = "0.3") double threshold) {
        return evaluationService.evaluateRetrieval(topK, threshold);
    }

    @PostMapping("answers")
    public AnswerEvaluationReport answers(@RequestParam(defaultValue = "5") int topK,
                                          @RequestParam(defaultValue = "0.3") double threshold,
                                          @RequestParam(required = false) Integer maxPerSource) {
        // bez CompressionQueryTransformer - pytania są niezależne, a transformer to dodatkowe wywołanie modelu
        return evaluationService.evaluateAnswers(new SupportOptions(topK, threshold, null, false, false, maxPerSource));
    }

}
