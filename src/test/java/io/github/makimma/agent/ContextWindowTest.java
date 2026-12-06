package io.github.makimma.agent;

import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.dto.ToolCall;
import io.github.makimma.dto.requests.ChatCompletionRequest.Message;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.properties.ContextProperties;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContextWindowTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void retainsTheFullHistoryWhenSummaryGenerationIsInterrupted() {
        var properties = smallWindow();
        var session = new ConversationSession();
        session.recordTurn(List.of(new Message("user", "Remember ORION-27. " + "old detail ".repeat(50)),
                new Message("assistant", "Saved.")));
        session.recordTurn(List.of(new Message("user", "Recent question"), new Message("assistant", "Recent answer")));
        var originalHistory = session.copyMessages();
        var window = new ContextWindow(new LlmClient(request -> {
            assertThat(request.tools()).isNull();
            return new ChatCompletionResponse(List.of(new ChatCompletionResponse.Choice(
                    new ChatCompletionResponse.Message("Partial summary"), "length")));
        }), "agent-model", JSON, properties);
        var turn = List.of(new Message("user", "Recall the code. " + "current detail ".repeat(45)));

        assertThatThrownBy(() -> window.prepare(session, turn, List.of(), List.of()))
                .isInstanceOf(LlmClientException.class).hasMessageContaining("incomplete conversation summary");
        assertThat(session.copyMessages()).isEqualTo(originalHistory);
    }

    @Test
    void shortensAnOversizedToolResultWithoutBreakingItsCallId() {
        var properties = smallWindow();
        var window = new ContextWindow(new LlmClient(request -> {
            throw new AssertionError("There are no completed turns to summarize.");
        }), "agent-model", JSON, properties);
        var call = new ToolCall("read-1", "function", new ToolCall.FunctionCall("read_file", "{\"path\":\"notes.md\"}"));
        var turn = new ArrayList<>(List.of(new Message("user", "Read the file."),
                new Message("assistant", null, List.of(call), null),
                new Message("tool", "😀 long result ".repeat(200), null, "read-1")));

        var request = window.prepare(new ConversationSession(), turn, List.of(), List.of());

        assertThat(request.messages()).isEqualTo(turn);
        assertThat(turn.get(1).toolCalls()).containsExactly(call);
        assertThat(turn.getLast().toolCallId()).isEqualTo("read-1");
        assertThat(turn.getLast().content()).startsWith("😀 long result")
                .endsWith("[Tool output truncated to fit the context window.]");
        assertThat(JSON.writeValueAsBytes(request).length + request.maxCompletionTokens() + properties.getSafetyMarginTokens())
                .isLessThanOrEqualTo(properties.getWindowTokens());
    }

    private static ContextProperties smallWindow() {
        var properties = new ContextProperties();
        properties.setWindowTokens(1400);
        properties.setMaxCompletionTokens(128);
        properties.setSummaryTokens(128);
        properties.setSafetyMarginTokens(64);
        properties.setRecentTurns(1);
        return properties;
    }
}
