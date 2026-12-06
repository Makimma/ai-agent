package io.github.makimma.agent;

import io.github.makimma.dto.requests.ChatCompletionRequest.Message;

import java.util.ArrayList;
import java.util.List;

public final class ConversationSession {
    private final List<List<Message>> turns = new ArrayList<>();

    List<Message> copyMessages() {
        var messages = new ArrayList<Message>();
        turns.forEach(messages::addAll);
        return messages;
    }

    void recordTurn(List<Message> messages) {
        turns.add(List.copyOf(messages));
    }
}
