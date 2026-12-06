package io.github.makimma.clients.llm;

import io.github.makimma.dto.requests.EmbeddingRequest;
import io.github.makimma.dto.responses.EmbeddingResponse;
import io.github.makimma.exceptions.LlmClientException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public final class EmbeddingClient {
    private final LiteLlmEmbeddingApi api;

    public EmbeddingClient(LiteLlmEmbeddingApi api) {
        this.api = api;
    }

    public EmbeddingResponse embed(String model, String input) {
        try {
            var response = api.embed(new EmbeddingRequest(model, input));
            if (response == null || response.model() == null || response.model().isBlank() ||
                    response.data() == null || response.data().size() != 1) {
                throw new LlmClientException("LiteLLM returned an invalid embedding response.");
            }
            var item = response.data().getFirst();
            if (item == null || item.embedding() == null || item.embedding().length == 0) {
                throw new LlmClientException("LiteLLM returned an invalid embedding vector.");
            }
            LiteLlmResponses.logUsage("embedding", model, response.usage());
            return response;
        } catch (RestClientResponseException ex) {
            throw LiteLlmResponses.httpError("LiteLLM embeddings", ex);
        } catch (RestClientException ex) {
            throw new LlmClientException("Failed to get an embedding from LiteLLM.", ex);
        }
    }
}
