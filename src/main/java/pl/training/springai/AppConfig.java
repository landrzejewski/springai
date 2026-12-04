package pl.training.springai;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import pl.training.springai.exercises.advisor.PiiMaskingAdvisor;
import pl.training.springai.exercises.advisor.UsageAdvisor;

@Configuration
public class AppConfig {

    public static final String DEFAULT_SESSION_ID = "default";

    @Bean
    public ChatClient openAiChatClient(OpenAiChatModel chatModel, SessionService sessionService) {
        //return ChatClient.create(chatModel);
        return ChatClient.builder(chatModel)
                //.defaultTools()
                .defaultAdvisors(advisorSpec -> advisorSpec
                        .advisors(SessionAdvisors.builder(sessionService)
                                .memory(memory -> memory.eventFilter(EventFilter.lastN(10)))
                                .build())
                        // Ćwiczenie 2: kolejność wynika z getOrder(), a nie z kolejności rejestracji
                        .advisors(new PiiMaskingAdvisor(), new UsageAdvisor())
                        // SessionMemoryAdvisor requires a session id on every request
                        .param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, DEFAULT_SESSION_ID)
                )
                .build();
    }

    // SessionRepository (JdbcSessionRepository) and SessionService are auto-configured
    // by spring-ai-starter-model-session-jdbc. In-memory alternative:
    //
    // @Bean
    // public SessionRepository sessionRepository() {
    //     return InMemorySessionRepository.builder().build();
    // }

}
