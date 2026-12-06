package io.github.makimma.agent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class AgentTaskService implements AutoCloseable {
    private final AgentRunner runner;
    private final ThreadPoolExecutor worker;
    private final JsonConversationStore store;
    // The worker is the sole owner of these sessions.
    private final Map<String, ConversationSession> sessions = new HashMap<>();

    public AgentTaskService(AgentRunner runner, int queueCapacity) {
        this(runner, queueCapacity, null);
    }

    public AgentTaskService(AgentRunner runner, int queueCapacity, JsonConversationStore store) {
        if (queueCapacity < 1) {
            throw new IllegalArgumentException("The agent task queue capacity must be at least one.");
        }
        this.runner = runner;
        this.store = store;
        this.worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity), Thread.ofPlatform().name("agent-task-", 0).factory());
    }

    public TaskHandle submit(String sessionId, String prompt) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("The session ID must not be blank.");
        }
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("The user prompt must not be blank.");
        }

        var task = new QueuedTask(sessionId, prompt);
        try {
            worker.execute(task);
        } catch (RejectedExecutionException ex) {
            String message = worker.isShutdown() ? "The agent task service is closed." : "The agent task queue is full.";
            throw new IllegalStateException(message, ex);
        }
        return new TaskHandle(UUID.randomUUID(), task.result.minimalCompletionStage());
    }

    @Override
    public void close() {
        worker.shutdown();
        try {
            while (!worker.awaitTermination(30, TimeUnit.SECONDS)) {
                // Finish accepted tasks before releasing the application resources.
            }
        } catch (InterruptedException ex) {
            for (var pending : worker.shutdownNow()) {
                ((QueuedTask) pending).result.cancel(false);
            }
            Thread.currentThread().interrupt();
        }
    }

    public record TaskHandle(UUID id, CompletionStage<String> result) {
    }

    private String runTask(String sessionId, String prompt) {
        var session = sessions.computeIfAbsent(sessionId,
                id -> store == null ? new ConversationSession() : store.load(id));
        saveIfDirty(sessionId, session);

        String answer;
        try {
            answer = runner.run(prompt, session);
        } catch (RuntimeException ex) {
            try {
                saveIfDirty(sessionId, session);
            } catch (IllegalStateException saveFailure) {
                saveFailure.addSuppressed(ex);
                throw saveFailure;
            }
            throw ex;
        }
        saveIfDirty(sessionId, session);
        return answer;
    }

    private void saveIfDirty(String sessionId, ConversationSession session) {
        if (store != null && session.isDirty()) {
            store.save(sessionId, session);
        }
    }

    private final class QueuedTask implements Runnable {
        private final String sessionId;
        private final String prompt;
        private final CompletableFuture<String> result = new CompletableFuture<>();

        private QueuedTask(String sessionId, String prompt) {
            this.sessionId = sessionId;
            this.prompt = prompt;
        }

        @Override
        public void run() {
            try {
                result.complete(runTask(sessionId, prompt));
            } catch (RuntimeException | Error ex) {
                result.completeExceptionally(ex);
                if (ex instanceof Error error) {
                    throw error;
                }
            }
        }
    }
}
