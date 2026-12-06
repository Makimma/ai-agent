package io.github.makimma.dto.responses;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.makimma.dto.ToolCall;

import java.util.List;

public record ChatCompletionResponse(List<Choice> choices, TokenUsage usage) {
    public ChatCompletionResponse(List<Choice> choices) {
        this(choices, null);
    }

    public record Choice(Message message, @JsonProperty("finish_reason") String finishReason) {
        public Choice(Message message) {
            this(message, null);
        }
    }

    public record Message(String content, @JsonProperty("tool_calls") List<ToolCall> toolCalls) {
        public Message(String content) {
            this(content, null);
        }
    }
}
