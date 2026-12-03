package pl.training.springai;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
public class ChatController {

    private final ChatClient chatClient;

    public ChatController(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @PostMapping("chat")
    public String chat(@RequestBody String text) {
        return chatClient.prompt(text)
                .call()
                .content();
    }

    @PostMapping("chat-with-straming")
    public Flux<String> chatWithStreaming(@RequestBody String text) {
        return chatClient.prompt(text)
                .stream()
                .content();
    }

}
