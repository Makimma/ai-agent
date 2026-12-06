package io.github.makimma.dto.responses;

import com.fasterxml.jackson.annotation.JsonProperty;

public record TokenUsage(
        @JsonProperty("prompt_tokens") Long promptTokens,
        @JsonProperty("completion_tokens") Long completionTokens,
        @JsonProperty("total_tokens") Long totalTokens
) {
}
