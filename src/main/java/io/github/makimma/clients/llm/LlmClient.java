package io.github.makimma.clients.llm;

import io.github.makimma.dto.requests.ChatCompletionRequest;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import io.github.makimma.exceptions.LlmClientException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
@RequiredArgsConstructor
public class LlmClient {

    private final LiteLlmApi liteLlmApi;

    public ChatCompletionResponse complete(ChatCompletionRequest request) {
        try {
            ChatCompletionResponse response = liteLlmApi.complete(request);

            if (response == null || response.choices() == null || response.choices().isEmpty()) {
                throw new LlmClientException("LiteLLM returned no choices");
            }

            return response;
        } catch (RestClientResponseException ex) {
            throw new LlmClientException(
                    "LiteLLM returned HTTP " + ex.getStatusCode().value(),
                    ex
            );
        } catch (RestClientException ex) {
            throw new LlmClientException("Failed to get a response from LiteLLM", ex);
        }
    }
}
