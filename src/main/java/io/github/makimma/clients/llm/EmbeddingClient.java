package io.github.makimma.clients.llm;

import io.github.makimma.dto.requests.EmbeddingRequest;
import io.github.makimma.dto.responses.EmbeddingResponse;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.observability.AgentObservations;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public final class EmbeddingClient {
    private final LiteLlmEmbeddingApi api;
    private final ObservationRegistry observations;

    public EmbeddingClient(LiteLlmEmbeddingApi api, ObservationRegistry observations) {
        this.api = api;
        this.observations = observations;
    }

    public EmbeddingResponse embed(String model, String input) {
        var observation = LiteLlmResponses.modelObservation(observations, "embedding", model);
        return AgentObservations.record(observation, () -> invoke(model, input, observation));
    }

    private EmbeddingResponse invoke(String model, String input, Observation observation) {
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
            LiteLlmResponses.logUsage(observation, "embedding", model, response.usage());
            return response;
        } catch (RestClientResponseException ex) {
            throw LiteLlmResponses.httpError(observation, "LiteLLM embeddings", ex);
        } catch (RestClientException ex) {
            throw new LlmClientException("Failed to get an embedding from LiteLLM.", ex);
        }
    }
}
