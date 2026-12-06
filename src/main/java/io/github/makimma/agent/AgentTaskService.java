package io.github.makimma.agent;

import io.github.makimma.observability.AgentObservations;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.MDC;

import java.util.HashMap;
import java.util.Locale;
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
    private final ObservationRegistry observations;
    // The worker is the sole owner of these sessions.
    private final Map<String, ConversationSession> sessions = new HashMap<>();

    public AgentTaskService(AgentRunner runner, int queueCapacity) {
        this(runner, queueCapacity, null);
    }

    public AgentTaskService(AgentRunner runner, int queueCapacity, JsonConversationStore store) {
        this(runner, queueCapacity, store, ObservationRegistry.NOOP);
    }

    public AgentTaskService(AgentRunner runner, int queueCapacity, JsonConversationStore store,
                            ObservationRegistry observations) {
        if (queueCapacity < 1) {
            throw new IllegalArgumentException("The agent task queue capacity must be at least one.");
        }
        this.runner = runner;
        this.store = store;
        this.observations = observations;
        this.worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity), Thread.ofPlatform().name("agent-task-", 0).factory());
    }

    public TaskHandle submit(String sessionId, String prompt) {
        return submit(sessionId, prompt, Channel.CLI);
    }

    public TaskHandle submit(String sessionId, String prompt, Channel channel) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("The session ID must not be blank.");
        }
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("The user prompt must not be blank.");
        }

        var task = new QueuedTask(sessionId, prompt, channel);
        try {
            worker.execute(task);
        } catch (RejectedExecutionException ex) {
            String message = worker.isShutdown() ? "The agent task service is closed." : "The agent task queue is full.";
            throw new IllegalStateException(message, ex);
        }
        return new TaskHandle(task.id, task.result.minimalCompletionStage());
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

    public enum Channel { CLI, TELEGRAM }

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
        private final UUID id = UUID.randomUUID();
        private final long enqueuedAt = System.nanoTime();
        private final String sessionId;
        private final String prompt;
        private final Channel channel;
        private final CompletableFuture<String> result = new CompletableFuture<>();

        private QueuedTask(String sessionId, String prompt, Channel channel) {
            this.sessionId = sessionId;
            this.prompt = prompt;
            this.channel = channel;
        }

        @Override
        public void run() {
            try {
                String taskId = id.toString();
                long queueWaitMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - enqueuedAt);
                var observation = Observation.createNotStarted("agent.task", observations)
                        .lowCardinalityKeyValue("agent.channel", channel.name().toLowerCase(Locale.ROOT))
                        .highCardinalityKeyValue("agent.task.id", taskId)
                        .highCardinalityKeyValue("agent.queue.wait_ms", Long.toString(queueWaitMillis));
                String answer = AgentObservations.record(observation, () -> {
                    try (var taskContext = MDC.putCloseable("taskId", taskId)) {
                        String response = runTask(sessionId, prompt);
                        observation.lowCardinalityKeyValue("outcome", "success");
                        return response;
                    }
                });
                result.complete(answer);
            } catch (RuntimeException | Error ex) {
                result.completeExceptionally(ex);
                if (ex instanceof Error error) {
                    throw error;
                }
            }
        }
    }
}
