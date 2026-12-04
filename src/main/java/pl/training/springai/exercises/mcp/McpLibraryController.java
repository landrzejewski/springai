package pl.training.springai.exercises.mcp;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.GetPromptRequest;
import io.modelcontextprotocol.spec.McpSchema.PromptMessage;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import pl.training.springai.exercises.advisor.UsageAdvisor;
import pl.training.springai.model.PromptRequest;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Ćwiczenie 9, krok 7: klient serwera MCP biblioteki.
 * <p>
 * <b>Tylko narzędzia biblioteki.</b> Autokonfiguracja tworzy jeden ToolCallbackProvider ze WSZYSTKICH połączeń
 * (np. mcp-search + library). Możliwe sposoby zawężenia:
 * <ul>
 *     <li>bean McpToolFilter - działa globalnie, na każdy ChatClient korzystający z autokonfigurowanego providera,
 *     więc nie nadaje się, gdy inny endpoint (McpController) ma widzieć wszystkie serwery,</li>
 *     <li>filtrowanie ToolCallback po nazwie lub prefiksie - kruche, nazwy narzędzi wybiera autor serwera
 *     i mogą się powtarzać między serwerami,</li>
 *     <li>wybrane rozwiązanie: własny SyncMcpToolCallbackProvider zbudowany tylko z klienta połączenia "library".
 *     Klient ma w clientInfo nazwę "&lt;spring.ai.mcp.client.name&gt; - &lt;nazwa połączenia&gt;", identyczną
 *     dla stdio (klucz w mcp-servers.json) i dla HTTP (klucz w connections), więc kod nie zależy od transportu.</li>
 * </ul>
 * <b>Tożsamość czytelnika</b> (krok 8) idzie przez ToolContext: SyncMcpToolCallback zamienia go na _meta wywołania
 * tools/call (ToolContextToMcpMetaConverter.defaultConverter()), a serwer czyta ją parametrem McpMeta.
 * Model nie widzi ToolContext, więc nie może podmienić czytelnika.
 */
@RestController
@RequestMapping("mcp-library")
public class McpLibraryController {

    // Musi być zgodny z LibraryMcpTools.READER_META_KEY w module mcp-server (moduły celowo nie dzielą kodu)
    private static final String READER_META_KEY = "readerName";

    private static final String SYSTEM_PROMPT = """
            You are a polite librarian at a city library.
            - Answer ONLY on the basis of data returned by the library tools. Never invent titles, authors or numbers of copies.
            - Use searchBooks to find books, checkAvailability before every reservation, reserveBook to reserve.
            - Never reserve a book without available copies; suggest an available alternative from the tool results instead.
            - After a successful reservation always give the reservation number.
            - Answer in the language of the reader's question.""";

    private final ChatClient chatClient;
    private final ChatClient statelessChatClient;
    private final ObjectProvider<List<McpSyncClient>> mcpSyncClients;
    private final String connectionName;
    // Provider cache'uje listę narzędzi (tools/list) - budujemy go raz, przy pierwszym użyciu, a nie przy starcie,
    // żeby aplikacja startowała także bez skonfigurowanego połączenia z biblioteką
    private volatile ToolCallbackProvider libraryTools;

    public McpLibraryController(OpenAiChatModel chatModel, SessionService sessionService,
                                ObjectProvider<List<McpSyncClient>> mcpSyncClients,
                                @Value("${mcp-library.connection-name:library}") String connectionName) {
        this.mcpSyncClients = mcpSyncClients;
        this.connectionName = connectionName;
        this.chatClient = ChatClient.builder(chatModel)
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(spec -> spec
                        .advisors(SessionAdvisors.builder(sessionService).build())
                        .advisors(new UsageAdvisor()))
                .build();
        // /recommend to jednorazowe zapytanie bez sesji - advisory sesji wymagają sessionId w każdym żądaniu
        this.statelessChatClient = ChatClient.builder(chatModel)
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(new UsageAdvisor())
                .build();
    }

    @PostMapping("{sessionId}")
    public Flux<String> chat(@PathVariable String sessionId,
                             @RequestBody PromptRequest promptRequest,
                             @RequestHeader(name = "X-Reader-Name", required = false) String readerName) {
        return chatClient.prompt()
                .user(promptRequest.userPromptText())
                .toolCallbacks(libraryTools())
                .toolContext(readerContext(readerName))
                // Prefiks: wspólna tabela sesji - bez niego /guarded/s1 i /mcp-library/s1 dzieliłyby historię rozmowy
                .advisors(SessionAdvisors.session("mcp-library:" + sessionId))
                .stream()
                .content();
    }

    /**
     * Zasób czytany bezpośrednio przez klienta MCP - bez modelu, bez tokenów, deterministycznie.
     */
    @GetMapping(value = "catalog", produces = MediaType.APPLICATION_JSON_VALUE)
    public String catalog() {
        var result = libraryClient().readResource(new ReadResourceRequest("library://catalog"));
        return result.contents().stream()
                .filter(TextResourceContents.class::isInstance)
                .map(contents -> ((TextResourceContents) contents).text())
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_GATEWAY, "library://catalog returned no text content"));
    }

    /**
     * Prompt z serwera: serwer zna swoją domenę i utrzymuje dobry prompt, klient tylko wypełnia argumenty.
     * Argumenty promptów MCP są zawsze napisami.
     */
    @PostMapping("recommend")
    public String recommend(@RequestBody RecommendRequest request,
                            @RequestHeader(name = "X-Reader-Name", required = false) String readerName) {
        var arguments = new HashMap<String, Object>();
        arguments.put("genre", request.genre());
        if (request.readerAge() != null) {
            arguments.put("readerAge", request.readerAge().toString());
        }
        var prompt = libraryClient().getPrompt(new GetPromptRequest("recommend-books", arguments));
        var messages = prompt.messages().stream()
                .map(this::toSpringAiMessage)
                .toList();
        return statelessChatClient.prompt()
                .messages(messages)
                .toolCallbacks(libraryTools())
                .toolContext(readerContext(readerName))
                .call()
                .content();
    }

    private ToolCallbackProvider libraryTools() {
        if (libraryTools == null) {
            libraryTools = SyncMcpToolCallbackProvider.builder()
                    .mcpClients(libraryClient())
                    .build();
        }
        return libraryTools;
    }

    private McpSyncClient libraryClient() {
        var suffix = " - " + connectionName;
        var clients = mcpSyncClients.getIfAvailable(List::of);
        return clients.stream()
                .filter(client -> client.getClientInfo().name().endsWith(suffix))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "No MCP connection named '%s'. Available: %s. Run the app with the mcp-library or mcp-library-stdio profile."
                                .formatted(connectionName, clients.stream()
                                        .map(client -> client.getClientInfo().name())
                                        .collect(Collectors.joining(", ")))));
    }

    private Map<String, Object> readerContext(String readerName) {
        return readerName == null || readerName.isBlank() ? Map.of() : Map.of(READER_META_KEY, readerName.trim());
    }

    private Message toSpringAiMessage(PromptMessage message) {
        var text = message.content() instanceof TextContent textContent ? textContent.text() : "";
        return message.role() == Role.ASSISTANT ? new AssistantMessage(text) : new UserMessage(text);
    }

}
