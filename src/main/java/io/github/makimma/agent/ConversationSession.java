package io.github.makimma.agent;

import io.github.makimma.dto.requests.ChatCompletionRequest.Message;

import java.util.ArrayList;
import java.util.List;

public final class ConversationSession {
    private static final int SCHEMA_VERSION = 1;

    private final List<List<Message>> turns = new ArrayList<>();
    private String summary = "";
    private boolean dirty;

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
        dirty = true;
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
        dirty = true;
    }

    boolean isDirty() {
        return dirty;
    }

    void markSaved() {
        dirty = false;
    }

    Snapshot snapshot() {
        return new Snapshot(SCHEMA_VERSION, summary, turns);
    }

    static ConversationSession restore(Snapshot snapshot) {
        var session = new ConversationSession();
        session.summary = snapshot.summary();
        session.turns.addAll(snapshot.turns());
        return session;
    }

    static Message summaryMessage(String summary) {
        return new Message("assistant", "Summary of earlier conversation turns:\n" + summary);
    }

    record Snapshot(int schemaVersion, String summary, List<List<Message>> turns) {
        Snapshot {
            if (schemaVersion != SCHEMA_VERSION || summary == null || turns == null) {
                throw new IllegalArgumentException("Invalid or unsupported conversation snapshot.");
            }
            turns = turns.stream().map(List::copyOf).toList();
        }
    }
}
