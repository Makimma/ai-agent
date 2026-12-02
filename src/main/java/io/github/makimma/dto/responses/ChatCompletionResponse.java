package io.github.makimma.dto.responses;

import java.util.List;

public record ChatCompletionResponse(List<Choice> choices) {
    public record Choice(Message message) {
    }

    public record Message(String content) {
    }
}
