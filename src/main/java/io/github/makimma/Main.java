package io.github.makimma;

import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.dto.requests.ChatCompletionRequest;
import io.github.makimma.properties.LlmProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

import java.util.List;

@SpringBootApplication
@ConfigurationPropertiesScan
public class Main {
    static void main(String[] args) {
        var context = SpringApplication.run(Main.class, args);
        var client = context.getBean(LlmClient.class);
        var properties = context.getBean(LlmProperties.class);

        var request = new ChatCompletionRequest(
                properties.getModel(),
                List.of(new ChatCompletionRequest.Message("user", "Ответь одним словом: готов"))
        );

        var response = client.complete(request);
        System.out.println(response.choices().getFirst().message().content());
    }
}