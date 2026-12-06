package io.github.makimma.clients.llm;

import io.github.makimma.dto.responses.TokenUsage;
import io.github.makimma.exceptions.LlmBudgetExceededException;
import io.github.makimma.exceptions.LlmClientException;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.ObservationView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

public final class LiteLlmResponses {
    private static final Logger LOGGER = LoggerFactory.getLogger(LiteLlmResponses.class);

    private LiteLlmResponses() {
    }

    static Observation modelObservation(ObservationRegistry registry, String operation, String model) {
        return Observation.createNotStarted("agent.model", ModelCall::new, registry)
                .lowCardinalityKeyValue("gen_ai.operation.name", operation)
                .lowCardinalityKeyValue("gen_ai.request.model", model);
    }

    public static ClientHttpRequestInterceptor correlateResponses(ObservationRegistry registry) {
        return (request, body, execution) -> {
            var response = execution.execute(request, body);
            ObservationView current = registry.getCurrentObservation();
            while (current instanceof Observation observation) {
                var context = observation.getContext();
                if (context instanceof ModelCall modelCall) {
                    observation.highCardinalityKeyValue("http.response.status_code",
                            Integer.toString(response.getStatusCode().value()));
                    String id = response.getHeaders().getFirst("x-litellm-call-id");
                    if (id != null && id.matches("[A-Za-z0-9_-]{1,128}")) {
                        modelCall.callId = id;
                        observation.highCardinalityKeyValue("litellm.call_id", id);
                    }
                    break;
                }
                current = context.getParentObservation();
            }
            return response;
        };
    }

    static void logUsage(Observation observation, String operation, String model, TokenUsage usage) {
        observation.lowCardinalityKeyValue("outcome", "success");
        var event = LOGGER.atInfo().addKeyValue("operation", operation).addKeyValue("model_alias", model)
                .addKeyValue("usage_available", usage != null);
        if (usage != null) {
            tagTokenCount(observation, "gen_ai.usage.input_tokens", usage.promptTokens());
            tagTokenCount(observation, "gen_ai.usage.output_tokens", usage.completionTokens());
            tagTokenCount(observation, "gen_ai.usage.total_tokens", usage.totalTokens());
            event.addKeyValue("prompt_tokens", usage.promptTokens())
                    .addKeyValue("completion_tokens", usage.completionTokens())
                    .addKeyValue("total_tokens", usage.totalTokens());
        }
        withCallId(event, observation).log("LiteLLM usage");
    }

    static LlmClientException httpError(Observation observation, String endpoint, RestClientResponseException cause) {
        boolean overBudget = false;
        try {
            var response = cause.getResponseBodyAs(ErrorResponse.class);
            overBudget = response != null && response.error() != null && "budget_exceeded".equals(response.error().type());
        } catch (RestClientException | IllegalStateException ignored) {
            // Some gateway errors have no JSON body.
        }
        withCallId(LOGGER.atWarn()
                        .addKeyValue("http_status", cause.getStatusCode().value())
                        .addKeyValue("error_type", overBudget ? "budget_exceeded" : "http_error"), observation)
                .log("LiteLLM request rejected");
        if (overBudget) {
            return new LlmBudgetExceededException(cause);
        }
        return new LlmClientException(endpoint + " returned HTTP " + cause.getStatusCode().value(), cause);
    }

    private static void tagTokenCount(Observation observation, String key, Long count) {
        if (count != null) {
            observation.highCardinalityKeyValue(key, count.toString());
        }
    }

    private static LoggingEventBuilder withCallId(LoggingEventBuilder event, Observation observation) {
        if (observation.getContext() instanceof ModelCall call && call.callId != null) {
            event.addKeyValue("litellm_call_id", call.callId);
        }
        return event;
    }

    private static final class ModelCall extends Observation.Context {
        private String callId;
    }

    private record ErrorResponse(Error error) {
        private record Error(String type) {
        }
    }
}
