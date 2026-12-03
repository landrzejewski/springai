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
