package io.github.makimma.clients.llm;

import io.github.makimma.dto.responses.TokenUsage;
import io.github.makimma.exceptions.LlmBudgetExceededException;
import io.github.makimma.exceptions.LlmClientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

final class LiteLlmResponses {
    private static final Logger LOGGER = LoggerFactory.getLogger(LiteLlmResponses.class);

    private LiteLlmResponses() {
    }

    static void logUsage(String operation, String model, TokenUsage usage) {
        var event = LOGGER.atInfo().addKeyValue("operation", operation).addKeyValue("model_alias", model)
                .addKeyValue("usage_available", usage != null);
        if (usage != null) {
            event.addKeyValue("prompt_tokens", usage.promptTokens())
                    .addKeyValue("completion_tokens", usage.completionTokens())
                    .addKeyValue("total_tokens", usage.totalTokens());
        }
        event.log("LiteLLM usage");
    }

    static LlmClientException httpError(String endpoint, RestClientResponseException cause) {
        try {
            var response = cause.getResponseBodyAs(ErrorResponse.class);
            if (response != null && response.error() != null && "budget_exceeded".equals(response.error().type())) {
                return new LlmBudgetExceededException(cause);
            }
        } catch (RestClientException | IllegalStateException ignored) {
            // Some gateway errors have no JSON body.
        }
        return new LlmClientException(endpoint + " returned HTTP " + cause.getStatusCode().value(), cause);
    }

    private record ErrorResponse(Error error) {
        private record Error(String type) {
        }
    }
}
