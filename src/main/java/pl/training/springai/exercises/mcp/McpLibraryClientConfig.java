package pl.training.springai.exercises.mcp;

import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import org.springframework.ai.mcp.customizer.McpClientCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpRequest;

/**
 * Ćwiczenie 9, krok 8: klient przekazuje token do serwera biblioteki (transport Streamable HTTP).
 * <p>
 * Autokonfiguracja wywołuje WSZYSTKIE beany McpClientCustomizer dla każdego połączenia, dlatego ten bean
 * działa obok customizera dla mcp-search z AppConfig - każdy reaguje tylko na swoją nazwę połączenia.
 * Token jest stały dla połączenia (jak hasło klienta), a nie dla użytkownika aplikacji - tożsamość czytelnika
 * idzie osobno, per wywołanie, w _meta (zobacz McpLibraryController).
 */
@Configuration
public class McpLibraryClientConfig {

    @Bean
    public McpClientCustomizer<HttpClientStreamableHttpTransport.Builder> libraryMcpClientCustomizer(
            @Value("${mcp-library.connection-name:library}") String connectionName,
            @Value("${mcp-library.token:}") String token) {
        return (name, builder) -> {
            if (connectionName.equals(name) && !token.isBlank()) {
                builder.requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + token));
            }
        };
    }

}
