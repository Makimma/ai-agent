package io.github.makimma.agent;

import io.github.makimma.dto.requests.ChatCompletionRequest.Message;

import java.util.ArrayList;
import java.util.List;

public final class ConversationSession {
    private final List<List<Message>> turns = new ArrayList<>();
    private String summary = "";

    List<Message> copyMessages() {
        var messages = new ArrayList<Message>();
        if (!summary.isEmpty()) {
            messages.add(summaryMessage(summary));
        }
        turns.forEach(messages::addAll);
        return messages;
    }

    void recordTurn(List<Message> messages) {
        turns.add(List.copyOf(messages));
    }

    String summary() {
        return summary;
    }

    int turnCount() {
        return turns.size();
    }

    List<List<Message>> oldestTurns(int count) {
        return turns.subList(0, count);
    }

    void compact(int count, String summary) {
        turns.subList(0, count).clear();
        this.summary = summary;
    }

    static Message summaryMessage(String summary) {
        return new Message("assistant", "Summary of earlier conversation turns:\n" + summary);
    }
}
