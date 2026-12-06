package io.github.makimma.clients.llm;

import io.github.makimma.dto.requests.ChatCompletionRequest;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.observability.AgentObservations;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class LlmClient {

    private final LiteLlmApi liteLlmApi;
    private final ObservationRegistry observations;

    public LlmClient(LiteLlmApi liteLlmApi) {
        this(liteLlmApi, ObservationRegistry.NOOP);
    }

    @Autowired
    public LlmClient(LiteLlmApi liteLlmApi, ObservationRegistry observations) {
        this.liteLlmApi = liteLlmApi;
        this.observations = observations;
    }

    public ChatCompletionResponse complete(ChatCompletionRequest request) {
        return complete(request, "chat_completion");
    }

    public ChatCompletionResponse summarize(ChatCompletionRequest request) {
        return complete(request, "compaction");
    }

    private ChatCompletionResponse complete(ChatCompletionRequest request, String operation) {
        var observation = LiteLlmResponses.modelObservation(observations, operation, request.model());
        return AgentObservations.record(observation, () -> invoke(request, operation, observation));
    }

    private ChatCompletionResponse invoke(ChatCompletionRequest request, String operation, Observation observation) {
        try {
            ChatCompletionResponse response = liteLlmApi.complete(request);

            if (response == null || response.choices() == null || response.choices().isEmpty()) {
                throw new LlmClientException("LiteLLM returned no choices");
            }

            LiteLlmResponses.logUsage(observation, operation, request.model(), response.usage());
            return response;
        } catch (RestClientResponseException ex) {
            throw LiteLlmResponses.httpError(observation, "LiteLLM", ex);
        } catch (RestClientException ex) {
            throw new LlmClientException("Failed to get a response from LiteLLM", ex);
        }
    }
}
