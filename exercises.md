# Ćwiczenia: Spring AI

Wszystkie ćwiczenia wykonujemy w tym projekcie (`pl.training.springai`). Możesz korzystać z istniejących klas
(`ChatClient` skonfigurowany w `AppConfig`, `Book`, `PromptRequest`, `TimestampAdvisor`) oraz z szablonów
w `src/main/resources/prompts/`. Nowe endpointy możesz dodać do `ChatController` albo, czytelniej, w osobnym
kontrolerze dla każdego ćwiczenia.

---

## Ćwiczenie 1: Analizator zgłoszeń klientów (szablony + structured output)

### Scenariusz

Firma e-commerce codziennie dostaje setki wiadomości od klientów: reklamacje, pytania o płatności, pochwały.
Obsługa chce, żeby każda wiadomość była **automatycznie sklasyfikowana** (czego dotyczy, jak bardzo jest pilna,
jaki ma wydźwięk) oraz żeby system **zaproponował szkic odpowiedzi**. Wynik ma trafiać do innego systemu
(np. kolejki zgłoszeń), więc musi mieć postać ustrukturyzowanego JSON-a, a nie swobodnego tekstu.

### Czego się nauczysz

- Jak przenieść prompt do zewnętrznego pliku `.st` i parametryzować go (`{language}`, `{input}`).
- Jak użyć techniki **few-shot**, czyli podać modelowi kilka przykładów, żeby nauczył się oczekiwanego formatu i stylu.
- Jak sprawić, żeby `ChatClient` zwrócił gotowy obiekt Javy (`.entity(...)`) zamiast `String`.
- Jak model radzi sobie z typami `enum`, liczbami i listami w odpowiedzi.

### Kroki

1. **Model danych.** W pakiecie `model` utwórz:
   - enum `Sentiment` z wartościami `POSITIVE`, `NEUTRAL`, `NEGATIVE`,
   - enum `Category` z wartościami `BILLING` (płatności, faktury), `DELIVERY` (dostawa), `PRODUCT` (jakość produktu), `OTHER`,
   - rekord `TicketAnalysis` z polami:
     - `Sentiment sentiment`: wydźwięk wiadomości,
     - `Category category`: czego dotyczy zgłoszenie,
     - `int urgency`: pilność w skali 1–5 (5 to sprawa krytyczna, np. klient grozi rezygnacją albo chodzi o pieniądze),
     - `List<String> keyIssues`: krótka lista konkretnych problemów wymienionych przez klienta,
     - `String suggestedReply`: uprzejmy szkic odpowiedzi do klienta.

2. **Szablon promptu.** Utwórz plik `src/main/resources/prompts/ticket-analysis.st`. Powinien zawierać:
   - rolę: „Jesteś analitykiem działu obsługi klienta…”,
   - opis każdej kategorii i skali pilności (model musi wiedzieć, co oznacza `urgency = 5`),
   - 3–4 przykłady par „wiadomość → analiza”, różne pod względem kategorii i sentymentu (wzoruj się na `few-shot.st` i endpoincie `/few-shot`),
   - parametr `{language}` określający język pola `suggestedReply`.

   > Uwaga: w plikach `.st` nawiasy klamrowe służą do parametrów. Jeśli w przykładach chcesz pokazać JSON,
   > zobacz, jak zrobiono to w `multi-step.st` (podwójne `{{ }}`).

3. **Endpoint pojedynczy.** Dodaj `POST /ticket-analysis?language=pl`:
   - treść wiadomości klienta przychodzi w body jako zwykły tekst,
   - szablon ładujesz przez `@Value("classpath:/prompts/ticket-analysis.st") Resource`,
   - z szablonu budujesz wiadomość systemową (`SystemPromptTemplate`), a treść zgłoszenia przekazujesz jako wiadomość użytkownika,
   - wynik zwracasz przez `.call().entity(TicketAnalysis.class)`.

4. **Endpoint wsadowy.** Dodaj `POST /ticket-analysis/batch`, który przyjmuje JSON-ową listę wiadomości
   (`List<String>`) i zwraca `List<TicketAnalysis>`, po jednej analizie na wiadomość, w tej samej kolejności.
   Do zwrócenia listy obiektów przyda się `ParameterizedTypeReference` (zobacz `/chat-with-structured-list-response`).
   Zastanów się: lepiej wysłać jedno zapytanie z całą listą, czy osobne zapytanie dla każdej wiadomości?
   Jakie są wady i zalety obu podejść (koszt, czas, ryzyko pomyłki w kolejności)?

5. **Dla chętnych: odporność na błędy.** Model czasem zwraca niepoprawny JSON (np. dopisze komentarz przed
   nawiasem). Złap wyjątek konwersji i ponów zapytanie maksymalnie 2 razy. Jeśli dalej się nie uda, zwróć
   HTTP 502 z czytelnym komunikatem.

### Jak sprawdzić, że działa

```bash
curl -X POST "localhost:8080/ticket-analysis?language=pl" \
  -H "Content-Type: text/plain" \
  -d "Paczka przyszła zniszczona, chcę zwrotu pieniędzy!"
```

Oczekiwany wynik (treść może się różnić):

```json
{
  "sentiment": "NEGATIVE",
  "category": "DELIVERY",
  "urgency": 4,
  "keyIssues": ["uszkodzona przesyłka", "żądanie zwrotu pieniędzy"],
  "suggestedReply": "Dzień dobry, bardzo przepraszamy..."
}
```

Sprawdź też wiadomość pozytywną („Świetny produkt, polecam!”) i neutralne pytanie o fakturę. Czy klasyfikacja jest sensowna?

---

## Ćwiczenie 2: Advisory: maskowanie danych osobowych i statystyki zużycia

### Scenariusz

Użytkownicy czatu często wpisują swoje dane osobowe: e-mail, telefon, PESEL. Z punktu widzenia RODO nie chcemy,
żeby te dane trafiały do zewnętrznego dostawcy modelu ani były zapisywane w bazie (pamięć sesji w PostgreSQL).
Dodatkowo zespół chce wiedzieć, **ile kosztuje** każde zapytanie, czyli ile zużyło tokenów i jak długo trwało.

Oba wymagania to tzw. **zagadnienia przekrojowe** (cross-cutting concerns): dotyczą każdego zapytania, niezależnie
od endpointu. W Spring AI rozwiązuje się je za pomocą **advisorów**, które działają podobnie do filtrów
w Servletach albo aspektów w AOP.

### Czego się nauczysz

- Jak zbudowany jest łańcuch advisorów i jak przechodzi przez niego żądanie i odpowiedź.
- Czym różni się modyfikacja **żądania** (przed wysłaniem do modelu) od modyfikacji **odpowiedzi**
  (`TimestampAdvisor` zmienia tylko odpowiedź).
- Jak obsłużyć oba tryby: `call` (synchroniczny) i `stream` (reaktywny, `Flux`).
- Dlaczego **kolejność** advisorów (`getOrder()`) ma znaczenie.

### Kroki

1. **`PiiMaskingAdvisor`** (pakiet `advisor`, implementuje `CallAdvisor` i `StreamAdvisor`):
   - przed przekazaniem żądania dalej (`chain.nextCall(...)` / `chain.nextStream(...)`) podmienia w treści
     wiadomości użytkownika:
     - adresy e-mail na `[EMAIL]`,
     - numery telefonów (np. `600 100 200`, `+48600100200`) na `[PHONE]`,
     - numery PESEL (11 cyfr) na `[PESEL]`,
   - do wykrywania użyj wyrażeń regularnych (`Pattern`). Zadbaj o to, żeby reguła telefonu nie „zjadała” PESEL-u
     i odwrotnie, bo kolejność podmian ma znaczenie,
   - wskazówka: nowe żądanie zbudujesz przez `chatClientRequest.mutate()`, a zmienioną treść użytkownika
     przez `chatClientRequest.prompt().augmentUserMessage(...)`.

2. **`UsageAdvisor`**:
   - mierzy czas od wysłania żądania do otrzymania odpowiedzi,
   - odczytuje liczbę tokenów: `response.chatResponse().getMetadata().getUsage()`
     (`getPromptTokens()`, `getCompletionTokens()`, `getTotalTokens()`),
   - wypisuje to do logu w czytelnej formie, np. `[USAGE] 1240 ms, prompt=85, completion=312, total=397`,
   - w trybie `stream` odpowiedź przychodzi w wielu kawałkach. Informacje o zużyciu zwykle są tylko w ostatnim
     kawałku, więc zapamiętuj je w trakcie (`doOnNext`), a wypisz po zakończeniu strumienia (`doOnComplete`).
     Uwaga: dla API zgodnego z OpenAI dostawca zwraca zużycie tokenów w streamingu tylko wtedy, gdy włączysz
     opcję `stream-usage: true` w konfiguracji czatu w `application.yml` (obok `model` i `temperature`). Bez niej licznik będzie pusty.

3. **Rejestracja i kolejność:**
   - zarejestruj oba advisory jako domyślne w `AppConfig` (obok advisora pamięci sesji),
   - ustaw `getOrder()` tak, żeby maskowanie wykonało się **przed** advisorem pamięci sesji.
     Wtedy w bazie zapisze się już zamaskowana treść,
   - eksperyment: odwróć kolejność i sprawdź, co trafi do bazy. Wyjaśnij, dlaczego tak się dzieje.

### Jak sprawdzić, że działa

```bash
curl -X POST localhost:8080/chat-with-conversation/test \
  -H "Content-Type: application/json" \
  -d '{"userPromptText": "Mój mail to jan@x.pl, tel. 600 100 200. Zapamiętaj go."}'
```

- W logu `SimpleLoggerAdvisor` / DEBUG widać, że do modelu poszło `Mój mail to [EMAIL], tel. [PHONE]...`.
- W tabelach sesji w bazie `training` (PostgreSQL) **nie ma** oryginalnego adresu ani telefonu.
- Na pytanie „Jaki jest mój e-mail?” model nie zna prawdziwego adresu.
- Po każdym zapytaniu (`/chat` i `/chat-with-straming`) w logu pojawia się linia `[USAGE] ...`.

---

## Ćwiczenie 3: Asystent biblioteki z narzędziami (tool calling)

### Scenariusz

Biblioteka miejska chce udostępnić czytelnikom czat, w którym można zapytać o książki i od razu je zarezerwować.
Model językowy **nie zna** zawartości katalogu tej biblioteki ani aktualnej liczby egzemplarzy. Gdyby odpowiadał
z własnej wiedzy, zmyślałby tytuły i dostępność (halucynacje).

Rozwiązaniem jest **tool calling**: udostępniamy modelowi zestaw metod Javy (narzędzi) z opisami. Model sam
decyduje, które narzędzie wywołać i z jakimi argumentami. Spring AI wykonuje metodę i odsyła wynik do modelu,
a model na jego podstawie formułuje odpowiedź. Jedno pytanie użytkownika może wymagać kilku wywołań narzędzi
po kolei.

### Czego się nauczysz

- Jak oznaczyć metody adnotacjami `@Tool` i `@ToolParam` i przekazać je do `ChatClient` (`.tools(...)`).
- Dlaczego **opisy narzędzi i parametrów** są kluczowe: model wybiera narzędzie wyłącznie na ich podstawie.
- Jak model łączy kilka wywołań w jeden łańcuch (wyszukaj → sprawdź → zarezerwuj).
- Jak połączyć narzędzia z pamięcią rozmowy.
- Jak ograniczyć halucynacje promptem systemowym.

### Kroki

1. **Katalog książek.** Utwórz klasę `BookRepository` (bean `@Component`), która trzyma w pamięci
   (np. w `ConcurrentHashMap`) kilkanaście książek (rekord `Book`) wraz z liczbą dostępnych egzemplarzy.
   Dodaj kilku autorów, np. Lem, Sapkowski, Tokarczuk, Orwell, i różne lata wydania. Ustaw dla co najmniej
   jednej książki 0 egzemplarzy, żeby dało się przetestować brak dostępności.

2. **Narzędzia.** Utwórz klasę `LibraryTools` (bean) z metodami:

   | Metoda | Co robi | Zwraca |
   |---|---|---|
   | `findBooksByAuthor(String author)` | wyszukuje książki autora (bez rozróżniania wielkości liter, dopasowanie częściowe) | `List<Book>` |
   | `findBooksByYearRange(int from, int to)` | książki wydane w podanym przedziale lat | `List<Book>` |
   | `checkAvailability(String title)` | liczba dostępnych egzemplarzy danego tytułu | `int` lub komunikat, że tytułu nie ma |
   | `reserveBook(String title, String readerName)` | zmniejsza liczbę egzemplarzy o 1 i generuje numer rezerwacji (np. `RES-1001`) | numer rezerwacji albo czytelny komunikat błędu |
   | `getCurrentDateTime()` | aktualna data i czas | `String` |

   - Każdą metodę oznacz `@Tool(description = "...")`, a każdy parametr `@ToolParam(description = "...")`.
     Opis ma mówić, **kiedy** model powinien użyć narzędzia, np. „Use when the user asks which books by a given author are available”.
   - `getCurrentDateTime()` jest potrzebne, bo model nie zna dzisiejszej daty. Bez niego nie odpowie poprawnie
     na pytanie „co wydano w ostatnich 5 latach?”.
   - Na początku każdej metody wypisz do logu nazwę narzędzia i argumenty, np.
     `[TOOL] findBooksByAuthor(author=Lem)`. Dzięki temu zobaczysz, co model faktycznie wywołał.

3. **Prompt systemowy.** Utwórz `src/main/resources/prompts/librarian.st`. Model ma:
   - przyjąć rolę uprzejmego bibliotekarza,
   - odpowiadać **wyłącznie** na podstawie danych z narzędzi i nigdy nie wymyślać tytułów, autorów ani liczby egzemplarzy,
   - przed rezerwacją sprawdzić dostępność,
   - odpowiadać w języku pytania.

4. **Endpoint.** Dodaj `POST /library/{sessionId}` (body: `PromptRequest`), który:
   - ustawia prompt systemowy z `librarian.st`,
   - przekazuje narzędzia: `.tools(libraryTools)`,
   - włącza pamięć rozmowy dla danej sesji: `.advisors(SessionAdvisors.session(sessionId))`
     (zobacz endpoint `/chat-with-conversation/{id}`),
   - zwraca odpowiedź jako `Flux<String>` lub `String`.

5. **Obserwacja.** Zadaj kilka pytań i prześledź w logu, jakie narzędzia zostały wywołane i w jakiej kolejności.
   Celowo zepsuj opis jednego narzędzia (np. wpisz w nim coś mylącego) i sprawdź, jak zmienia się zachowanie modelu.

### Dla chętnych

- **`ToolContext`:** teraz model sam podaje `readerName`, więc użytkownik może napisać „zarezerwuj na
  nazwisko Kowalski” i podszyć się pod kogoś innego. Przekaż nazwisko czytelnika z backendu
  (`.toolContext(Map.of("reader", ...))`, np. z nagłówka HTTP), a w `reserveBook` odczytaj je z parametru `ToolContext`.
  Zastanów się, dlaczego takie rozwiązanie jest bezpieczniejsze.
- **`returnDirect`:** oznacz `checkAvailability` jako `@Tool(returnDirect = true)`. Wynik narzędzia trafi wtedy
  bezpośrednio do użytkownika, z pominięciem modelu. Porównaj odpowiedzi i zastanów się, kiedy to ma sens.
- **Błędy w narzędziach:** niech `reserveBook` rzuca wyjątek, gdy brak egzemplarzy. Co zobaczy model,
  a co użytkownik? Jak sprawić, żeby model dostał czytelny komunikat i przekazał go użytkownikowi?

### Jak sprawdzić, że działa

```bash
curl -X POST localhost:8080/library/s1 \
  -H "Content-Type: application/json" \
  -d '{"userPromptText": "Jakie książki Lema macie? Zarezerwuj pierwszą dostępną dla Anny"}'
```

- W logu widać kolejno: `findBooksByAuthor`, `checkAvailability` i `reserveBook`.
- Odpowiedź zawiera listę książek Lema z katalogu i numer rezerwacji.
- Kolejne pytanie w **tej samej** sesji: „Ile egzemplarzy tej książki zostało?” jest poprawnie powiązane z poprzednią rozmową, a liczba jest mniejsza o 1.
- To samo pytanie w **innej** sesji (`/library/s2`) nie wie, o którą książkę chodzi.
- Pytanie o autora spoza katalogu (np. „Macie coś Kinga?”) kończy się informacją, że takich książek nie ma, a nie zmyśloną listą.
- Próba rezerwacji książki z liczbą egzemplarzy 0 kończy się czytelną informacją o braku dostępności.

---

## Ćwiczenie 4: Baza wiedzy sklepu: pipeline ETL do wektorowej bazy danych

### Scenariusz

Sklep e-commerce z Ćwiczenia 1 ma rozproszoną dokumentację dla klientów: regulamin (PDF), politykę zwrotów
i reklamacji (Markdown), FAQ dotyczące dostaw (plik tekstowy) i cennik wysyłek (strona HTML). Obsługa chce,
żeby czat odpowiadał na pytania klientów **na podstawie tych dokumentów**, a nie z ogólnej wiedzy modelu.

Zanim cokolwiek trafi do modelu, dokumenty trzeba przygotować: wczytać, pociąć na fragmenty, opisać metadanymi
i zapisać jako wektory w PostgreSQL (pgvector). To jest etap **indeksowania** (ETL), który w praktyce
uruchamia się offline, a nie przy każdym zapytaniu.

### Czego się nauczysz

- Jak użyć różnych `DocumentReader`-ów (`PagePdfDocumentReader`, `MarkdownDocumentReader`, `TextReader`,
  `JsoupDocumentReader`) i sprowadzić je do jednej listy `Document`.
- Jak rozmiar fragmentu (`TokenTextSplitter`) wpływa na liczbę i jakość chunków.
- Jak nadawać metadane, które później posłużą do filtrowania i cytowania źródeł.
- Jak zrobić **ponowne indeksowanie** bez duplikatów w bazie wektorowej.

### Kroki

1. **Dokumenty źródłowe.** W `src/main/resources/kb/` przygotuj 4 pliki (treść może wygenerować model albo
   możesz napisać ją sam, ważne, żeby zawierała konkretne liczby i reguły, których model nie może znać):
   - `regulamin.pdf`: kilka stron, m.in. termin na odstąpienie od umowy, dane sprzedawcy, sposoby płatności,
   - `zwroty.md`: polityka zwrotów i reklamacji z nagłówkami (`##`) dla każdej sytuacji (zwrot, reklamacja, wymiana),
   - `faq-dostawy.txt`: pytania i odpowiedzi o dostawach, oddzielone pustą linią,
   - `cennik-wysylek.html`: tabela z cenami wysyłki dla kilku przewoźników i progiem darmowej dostawy.

   > Wskazówka: wymyśl reguły, które są **inne niż typowe**, np. 21 dni na zwrot zamiast 14 albo darmowa
   > dostawa od 179 zł. Dzięki temu łatwo odróżnisz odpowiedź z dokumentów od odpowiedzi „z głowy” modelu.

2. **Serwis indeksujący.** Utwórz klasę `KnowledgeBaseIngestionService` (pakiet `exercises.kb`), która:
   - dla każdego pliku dobiera właściwy reader (wzoruj się na endpointach `/read-markdown`, `/split`, `/ingest`
     w `RagController`),
   - do każdego dokumentu dodaje metadane: `source` (nazwa pliku), `docType` (`TERMS`, `RETURNS`, `SHIPPING`, `FAQ`)
     oraz `version` (np. data indeksowania),
   - dzieli dokumenty przez `TokenTextSplitter` z konfigurowalnym rozmiarem fragmentu,
   - zapisuje fragmenty do `PgVectorStore`.

3. **Endpoint indeksowania.** Dodaj `POST /kb/ingest?chunkSize=300`, który uruchamia pipeline i zwraca
   statystyki: liczbę wczytanych dokumentów i liczbę zapisanych fragmentów **dla każdego pliku osobno**.

4. **Brak duplikatów.** Uruchom indeksowanie dwa razy i sprawdź (np. przez `/rag-debug` albo zapytaniem SQL do
   tabeli `vector_store`), co się stało. Następnie popraw serwis tak, żeby ponowne indeksowanie pliku najpierw
   usuwało jego stare fragmenty. Przyda się `vectorStore.delete(...)` z wyrażeniem filtra po metadanej `source`.

5. **Podgląd przed zapłaceniem za embeddingi.** Dodaj `GET /kb/preview?chunkSize=...`, który wykonuje
   wszystko poza zapisem do bazy i zwraca listę fragmentów (początek treści, długość, metadane). Porównaj wyniki
   dla `chunkSize` = 50, 300 i 1000. Który rozmiar dzieli dokumenty w „sensownych” miejscach, a który rozcina
   tabelę z cennikiem albo pojedyncze pytanie z FAQ na pół?

### Dla chętnych

- **Wzbogacanie metadanych:** dodaj do pipeline'u `KeywordMetadataEnricher` (zobacz `/enrich`). Zmierz, ile
  trwa indeksowanie z enricherem i bez niego, i policz, ile dodatkowych wywołań modelu to kosztuje.
- **Własny splitter dla FAQ:** `TokenTextSplitter` nie wie nic o strukturze pytań i odpowiedzi. Napisz własny
  `DocumentTransformer`, który tnie FAQ po pustych liniach, tak żeby każde pytanie razem z odpowiedzią było
  jednym fragmentem.

### Jak sprawdzić, że działa

```bash
curl -X POST "localhost:8080/kb/ingest?chunkSize=300"
```

- Odpowiedź zawiera statystyki dla wszystkich 4 plików, a liczba fragmentów rośnie, gdy zmniejszasz `chunkSize`.
- W tabeli `vector_store` każdy wiersz ma w kolumnie `metadata` pola `source`, `docType` i `version`.
- Po dwukrotnym wywołaniu `/kb/ingest` liczba wierszy w tabeli jest taka sama jak po pierwszym.
- `/kb/preview` nie zmienia liczby wierszy w bazie.

---

## Ćwiczenie 5: Asystent obsługi klienta z RAG (retrieval, augmentacja, źródła)

### Scenariusz

Mając zaindeksowaną bazę wiedzy z Ćwiczenia 4, budujemy czat dla klientów sklepu. Wymagania biznesowe są ostre:
- asystent **nie może zmyślać** regulaminu. Jeśli odpowiedzi nie ma w dokumentach, ma to uczciwie powiedzieć
  i odesłać do konsultanta,
- każda odpowiedź ma wskazywać **źródło** (z którego dokumentu pochodzi informacja), żeby konsultant mógł ją zweryfikować,
- klienci pytają po polsku, w skrócie i z literówkami, często dopytując („a ile to kosztuje?”).

### Czego się nauczysz

- Jak skonfigurować `RetrievalAugmentationAdvisor` z `VectorStoreDocumentRetriever` i `ContextualQueryAugmenter`.
- Jak `topK` i `similarityThreshold` wpływają na to, co trafia do kontekstu.
- Jak zachowuje się RAG przy **pustym kontekście** i jak to kontrolować.
- Jak przekazać filtr metadanych **dynamicznie, per zapytanie**, zamiast budować retriever od nowa.
- Jak połączyć RAG z pamięcią rozmowy, żeby pytania uzupełniające miały sens.

### Kroki

1. **Podstawowy endpoint.** Dodaj `POST /support/{sessionId}` (body: `PromptRequest`) w osobnym kontrolerze
   `SupportController`. Użyj `RetrievalAugmentationAdvisor` z retrieverem na `PgVectorStore`
   (zobacz `/basic-rag-query`). Zadaj kilka pytań o reguły, które sam wymyśliłeś w Ćwiczeniu 4, i sprawdź,
   czy odpowiedzi pochodzą z dokumentów.

2. **Pusty kontekst.** Zapytaj o coś spoza bazy wiedzy (np. „Jaki jest przepis na pizzę?”). Następnie
   skonfiguruj `ContextualQueryAugmenter` z `allowEmptyContext(false)` i własnym `emptyContextPromptTemplate`,
   który każe odpowiedzieć po polsku: „Nie znalazłem tej informacji w dokumentacji sklepu. Przekazuję pytanie
   do konsultanta.” Porównaj zachowanie przed zmianą i po niej.

3. **Strojenie wyszukiwania.** Wyprowadź `topK` i `similarityThreshold` jako parametry zapytania (z rozsądnymi
   wartościami domyślnymi). Dla 5 przygotowanych pytań sprawdź, co trafia do kontekstu przy progu 0.0, 0.3, 0.5
   i 0.7. Zanotuj, przy jakim progu zaczynają znikać poprawne fragmenty, a przy jakim do kontekstu wpadają
   fragmenty niezwiązane z pytaniem.

   > Wskazówka: żeby zobaczyć, jakie dokumenty trafiły do kontekstu, włącz logowanie DEBUG dla
   > `org.springframework.ai.rag` albo dodaj `SimpleLoggerAdvisor`.

4. **Filtr per zapytanie.** Dodaj opcjonalny parametr `docType` (np. `RETURNS`). Zamiast budować nowy retriever,
   przekaż filtr w czasie wywołania przez parametr advisora `VectorStoreDocumentRetriever.FILTER_EXPRESSION`
   (`.advisors(a -> a.param(...))`). Porównaj to podejście z ręcznym budowaniem filtra w `/rag-filter-by-metadata`.

5. **Cytowanie źródeł.** Zmień sposób formatowania kontekstu (`documentFormatter` w `ContextualQueryAugmenter`
   albo własny `promptTemplate`) tak, żeby każdy fragment był poprzedzony nazwą pliku z metadanej `source`.
   W instrukcji dla modelu wymagaj, żeby na końcu odpowiedzi podał listę źródeł w formacie `Źródła: zwroty.md, regulamin.pdf`.

6. **Pytania uzupełniające.** Dołącz pamięć rozmowy (`SessionAdvisors.session(sessionId)`) i zadaj dwa pytania
   z rzędu: „Ile mam czasu na zwrot towaru?”, a potem „A kto płaci za odesłanie?”. Drugie pytanie samo w sobie
   nie zawiera słowa „zwrot”, więc wyszukiwanie wektorowe może trafić w złe fragmenty. Dodaj
   `CompressionQueryTransformer`, który przepisze pytanie z uwzględnieniem historii rozmowy, i porównaj wyniki.
   Zastanów się, w jakiej kolejności muszą działać advisor pamięci i advisor RAG, żeby to zadziałało.

### Dla chętnych

- **Structured output z RAG:** zwracaj odpowiedź jako rekord `SupportAnswer(String answer, List<String> sources,
  boolean escalateToHuman)`. Kiedy model powinien ustawić `escalateToHuman = true`?
- **Pytania po polsku, dokumenty po angielsku:** zaindeksuj jeden dokument w języku angielskim i sprawdź, czy
  znajduje się dla polskich pytań. Czy `TranslationQueryTransformer` (zobacz `/rag-rewrite-query`) pomaga,
  czy szkodzi, skoro model embeddingów `bge-m3` jest wielojęzyczny?
- **`QuestionAnswerAdvisor`:** zbuduj ten sam endpoint z prostszym `QuestionAnswerAdvisor`. Czego w nim
  brakuje w porównaniu z `RetrievalAugmentationAdvisor`?

### Jak sprawdzić, że działa

```bash
curl -X POST localhost:8080/support/k1 \
  -H "Content-Type: application/json" \
  -d '{"userPromptText": "Ile mam dni na zwrot towaru kupionego przez internet?"}'
```

- Odpowiedź zawiera liczbę dni z **Twojego** dokumentu (np. 21), a nie ustawowe 14, i kończy się linią `Źródła: ...`.
- Pytanie o pizzę kończy się komunikatem o przekazaniu do konsultanta, bez zmyślonej odpowiedzi.
- Z `docType=SHIPPING` pytanie o zwroty nie znajduje odpowiedzi (filtr działa).
- W sesji `k1` pytanie „A kto płaci za odesłanie?” dostaje odpowiedź dotyczącą zwrotów, a w nowej sesji nie.

---

## Ćwiczenie 6: Agentic RAG: wyszukiwanie semantyczne jako narzędzie bibliotekarza

### Scenariusz

Asystent biblioteki z Ćwiczenia 3 potrafi szukać książek po autorze i latach wydania, ale nie radzi sobie
z pytaniami typu „poleć mi coś o projektowaniu systemów rozproszonych” albo „szukam czegoś podobnego do
Clean Code”. Do tego potrzebne jest wyszukiwanie **po znaczeniu** opisów książek, czyli wyszukiwanie wektorowe.

W Ćwiczeniu 5 RAG działał zawsze, przy każdym pytaniu. Tutaj robimy inaczej: wyszukiwanie wektorowe staje się
**jednym z narzędzi**, a model sam decyduje, czy go potrzebuje. Na pytanie „Ile egzemplarzy Solaris zostało?”
nie ma sensu przeszukiwać bazy wektorowej.

### Czego się nauczysz

- Czym różni się RAG „zawsze włączony” (advisor) od RAG „na żądanie” (narzędzie, tzw. agentic RAG).
- Jak połączyć wyszukiwanie wektorowe z filtrowaniem po metadanych w jednym narzędziu.
- Jak model łączy wyniki wyszukiwania semantycznego z innymi narzędziami (dostępność, rezerwacja).

### Kroki

1. **Dane.** Upewnij się, że katalog z `books-catalog.json` jest w `PgVectorStore` (`/init-pgvector`).
   Rozszerz katalog o kilkanaście książek, w tym te z Twojego `BookRepository` z Ćwiczenia 3 (z opisami!),
   tak żeby oba źródła opisywały te same tytuły.

2. **Narzędzie wyszukiwania.** W `LibraryTools` (albo w osobnej klasie `SemanticSearchTools`) dodaj metodę
   `searchBooksByTopic(String topic, String genre, Integer minYear)`:
   - wykonuje `similaritySearch` na `PgVectorStore`,
   - `genre` i `minYear` są opcjonalne. Jeśli model je poda, buduje z nich filtr metadanych
     (zobacz `buildFilterExpression` w `RagController`),
   - zwraca listę krótkich rekordów (tytuł, autor, rok, fragment opisu, wynik podobieństwa `score`), a nie surowe `Document`.

   Opisz w `@Tool`, **kiedy** model ma używać tego narzędzia, a kiedy `findBooksByAuthor`.

3. **Prompt.** Zaktualizuj `librarian.st`: przy pytaniach o temat lub polecenie książki model ma najpierw
   użyć wyszukiwania semantycznego, a przed rezerwacją sprawdzić dostępność. Nie może polecać książek, których
   nie zwróciło żadne narzędzie.

4. **Obserwacja.** Zadaj serię pytań i w logu sprawdź, kiedy model wywołuje `searchBooksByTopic`, a kiedy nie:
   - „Ile egzemplarzy Solaris zostało?”,
   - „Poleć mi coś o mikroserwisach wydane po 2015 roku”,
   - „Szukam czegoś podobnego do Clean Code. Jeśli jest dostępne, zarezerwuj dla Anny”.

5. **Porównanie.** Dodaj drugi endpoint `/library-rag/{sessionId}`, w którym zamiast narzędzia używasz
   `RetrievalAugmentationAdvisor` (RAG przy każdym pytaniu). Porównaj oba podejścia pod kątem liczby tokenów
   (przyda się `UsageAdvisor` z Ćwiczenia 2), czasu odpowiedzi i jakości odpowiedzi na powyższe pytania.

### Dla chętnych

- **Próg podobieństwa w narzędziu:** co powinno zwrócić narzędzie, gdy nic nie przekracza progu? Pusta lista,
  komunikat tekstowy, a może najlepszy wynik z ostrzeżeniem? Sprawdź, jak każdy wariant wpływa na odpowiedź modelu.
- **Wiele zapytań:** użyj `MultiQueryExpander` w narzędziu, żeby szukać kilkoma sformułowaniami naraz, a wyniki
  połącz bez duplikatów. Czy wyniki są lepsze? Ile to kosztuje?

### Jak sprawdzić, że działa

```bash
curl -X POST localhost:8080/library/s10 \
  -H "Content-Type: application/json" \
  -d '{"userPromptText": "Poleć mi coś o mikroserwisach wydane po 2015 roku"}'
```

- W logu widać wywołanie `searchBooksByTopic` z argumentem `minYear=2015` (lub podobnym).
- Polecone książki pochodzą z katalogu i spełniają warunek roku.
- Pytanie o liczbę egzemplarzy **nie** wywołuje wyszukiwania semantycznego.
- W wariancie z advisorem zużycie tokenów promptu jest wyraźnie wyższe dla pytań, które RAG-a nie potrzebują.

---

## Ćwiczenie 7: Ewaluacja jakości RAG

### Scenariusz

Zespół chce zmienić rozmiar fragmentów z 300 na 800 tokenów i podnieść `topK`. Ktoś twierdzi, że odpowiedzi
będą lepsze, ktoś inny, że gorsze. Zamiast zgadywać na podstawie kilku ręcznych pytań, chcemy mieć
**powtarzalny pomiar**: zestaw pytań testowych i liczby, które pokażą, czy zmiana coś poprawiła.

Ocena RAG ma dwa niezależne poziomy:
- **retrieval**: czy do kontekstu trafiły właściwe fragmenty?
- **generacja**: czy odpowiedź jest zgodna z kontekstem i odpowiada na pytanie?

### Czego się nauczysz

- Jak zbudować zestaw testowy (pytanie, oczekiwane źródło, oczekiwana odpowiedź).
- Jak mierzyć jakość wyszukiwania metryką *hit rate@k*.
- Jak użyć `RelevancyEvaluator` i `FactCheckingEvaluator` (model ocenia odpowiedź innego wywołania, tzw. LLM-as-a-judge).
- Dlaczego parametry RAG (rozmiar fragmentu, `topK`, próg) warto dobierać pomiarem, a nie intuicją.

### Kroki

1. **Zestaw testowy.** Utwórz `src/main/resources/kb/eval-set.json` z co najmniej 15 pozycjami:
   `question`, `expectedSource` (nazwa pliku z Ćwiczenia 4), `expectedAnswer` (krótko, np. „21 dni”).
   Uwzględnij różne rodzaje pytań:
   - pytania wprost z dokumentu,
   - pytania sformułowane innymi słowami niż w dokumencie (synonimy, potoczny język, literówki),
   - 3 pytania, na które w bazie wiedzy **nie ma** odpowiedzi (`expectedSource: null`).

2. **Ocena wyszukiwania.** Dodaj `POST /kb/eval/retrieval?topK=5&threshold=0.3`, który dla każdego pytania
   wykonuje samo wyszukiwanie (bez modelu czatu) i sprawdza, czy wśród zwróconych fragmentów jest fragment
   z `expectedSource`. Zwróć:
   - `hitRate`: odsetek pytań, dla których znaleziono właściwe źródło,
   - listę pytań, które „nie trafiły”, wraz z tym, co zostało zwrócone,
   - dla pytań bez odpowiedzi: czy wyszukiwanie zwróciło pustą listę.

3. **Ocena odpowiedzi.** Dodaj `POST /kb/eval/answers`, który dla każdego pytania wywołuje asystenta
   z Ćwiczenia 5, a następnie ocenia wynik:
   - `RelevancyEvaluator`: czy odpowiedź dotyczy pytania i kontekstu,
   - `FactCheckingEvaluator`: czy odpowiedź jest poparta pobranymi dokumentami (wykrywanie halucynacji).

   Do `EvaluationRequest` potrzebne są pytanie, dokumenty z kontekstu i odpowiedź. Dokumenty użyte przez
   `RetrievalAugmentationAdvisor` znajdziesz w kontekście odpowiedzi (`chatClientResponse().context()`,
   klucz `RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT`). Zwróć odsetek pozytywnych ocen i listę odpowiedzi ocenionych negatywnie.

4. **Eksperyment.** Wypełnij tabelę, każdorazowo indeksując bazę od nowa (`/kb/ingest`) i uruchamiając obie ewaluacje:

   | chunkSize | topK | threshold | hitRate | relevancy | fact-checking |
   |---|---|---|---|---|---|
   | 100 | 3 | 0.3 | | | |
   | 300 | 5 | 0.3 | | | |
   | 800 | 5 | 0.3 | | | |
   | 300 | 10 | 0.0 | | | |

   Która konfiguracja wypada najlepiej? Czy najlepszy `hitRate` oznacza też najlepsze odpowiedzi?

5. **Wnioski.** Odpowiedz krótko na pytania:
   - Dlaczego do oceny lepiej używać innego (lub mocniejszego) modelu niż ten, który generuje odpowiedzi?
   - Na ile można ufać ocenie wystawionej przez model? Sprawdź ręcznie 3–4 odpowiedzi ocenione negatywnie.
   - Jak włączyć taką ewaluację do CI, skoro wyniki modelu nie są w pełni deterministyczne?

### Dla chętnych

- **Test JUnit:** przenieś ewaluację do testu (`@SpringBootTest`), który kończy się błędem, gdy `hitRate`
  spadnie poniżej ustalonego progu, np. 0.8.
- **Własny `DocumentPostProcessor`:** napisz post-processor, który odrzuca fragmenty z tego samego `source`
  powyżej limitu (np. maksymalnie 2 na plik), żeby kontekst był bardziej zróżnicowany. Zmierz, czy poprawia to wyniki.

### Jak sprawdzić, że działa

```bash
curl -X POST "localhost:8080/kb/eval/retrieval?topK=5&threshold=0.3"
```

Oczekiwany wynik (wartości będą inne):

```json
{
  "hitRate": 0.83,
  "misses": [
    { "question": "czy moge oddac buty po 3 tygodniach", "expectedSource": "zwroty.md", "returnedSources": ["faq-dostawy.txt"] }
  ],
  "noAnswerQuestionsWithEmptyResult": 2
}
```

- Zmiana `chunkSize` lub `topK` daje mierzalnie inne wyniki.
- `/kb/eval/answers` wskazuje co najmniej jedną słabą odpowiedź, którą da się poprawić zmianą konfiguracji lub promptu.
