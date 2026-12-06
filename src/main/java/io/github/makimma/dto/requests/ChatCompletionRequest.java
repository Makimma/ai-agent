package io.github.makimma.dto.requests;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.makimma.dto.ToolCall;
import io.github.makimma.tools.ToolDefinition;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatCompletionRequest(
        String model,
        List<Message> messages,
        List<FunctionTool> tools,
        @JsonProperty("max_completion_tokens") Integer maxCompletionTokens
) {
    public ChatCompletionRequest(String model, List<Message> messages) {
        this(model, messages, null);
    }

    public ChatCompletionRequest(String model, List<Message> messages, List<FunctionTool> tools) {
        this(model, messages, tools, null);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Message(
            String role,
            String content,
            @JsonProperty("tool_calls") List<ToolCall> toolCalls,
            @JsonProperty("tool_call_id") String toolCallId
    ) {
        public Message(String role, String content) {
            this(role, content, null, null);
        }
    }

    public record FunctionTool(String type, ToolDefinition function) {
    }
}
