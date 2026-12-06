package io.github.makimma.agent;

import io.github.makimma.clients.llm.LiteLlmApi;
import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.dto.requests.ChatCompletionRequest;
import io.github.makimma.dto.requests.ChatCompletionRequest.Message;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.tools.workspace.AgentsMdLoader;
import io.github.makimma.tools.workspace.SkillsMdLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentTaskServiceTest {
    @TempDir
    Path workspace;

    @Test
    void processesQueuedTasksInOrderAndKeepsHistoryPerSession() throws Exception {
        var firstStarted = new CountDownLatch(1);
        var finishFirst = new CountDownLatch(1);
        var requests = new CopyOnWriteArrayList<ChatCompletionRequest>();
        var runner = runner(request -> {
            requests.add(request);
            return switch (requests.size()) {
                case 1 -> {
                    firstStarted.countDown();
                    await(finishFirst);
                    yield reply("Code saved");
                }
                case 2 -> reply("ORION-27");
                case 3 -> reply("New session");
                default -> throw new AssertionError("Unexpected gateway request.");
            };
        });

        var tasks = new AgentTaskService(runner, 2);
        try (tasks) {
            var first = tasks.submit("owner", "Remember ORION-27");
            AgentTaskService.TaskHandle second;
            AgentTaskService.TaskHandle third;
            try {
                assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();
                second = tasks.submit("owner", "Recall the code");
                third = tasks.submit("other", "Start separately");
                assertThat(requests).hasSize(1);
                assertThat(second.result().toCompletableFuture()).isNotDone();
                assertThat(third.result().toCompletableFuture()).isNotDone();
                assertThatThrownBy(() -> tasks.submit("owner", "One more"))
                        .isInstanceOf(IllegalStateException.class).hasMessage("The agent task queue is full.");
            } finally {
                finishFirst.countDown();
            }

            assertThat(List.of(first.id(), second.id(), third.id())).doesNotHaveDuplicates();
            assertThat(first.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).isEqualTo("Code saved");
            assertThat(second.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).isEqualTo("ORION-27");
            assertThat(third.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).isEqualTo("New session");
            assertThat(requests.get(1).messages()).containsExactly(
                    new Message("user", "Remember ORION-27"),
                    new Message("assistant", "Code saved"),
                    new Message("user", "Recall the code"));
            assertThat(requests.get(2).messages()).containsExactly(new Message("user", "Start separately"));
        }
        assertThatThrownBy(() -> tasks.submit("owner", "After shutdown"))
                .isInstanceOf(IllegalStateException.class).hasMessage("The agent task service is closed.");
    }

    @Test
    void keepsProcessingTheQueueAfterATaskFails() throws Exception {
        var requests = new CopyOnWriteArrayList<ChatCompletionRequest>();
        var runner = runner(request -> {
            requests.add(request);
            return switch (requests.size()) {
                case 1 -> reply("First answer");
                case 2 -> throw new LlmClientException("Gateway unavailable.");
                case 3 -> reply("Next answer");
                default -> throw new AssertionError("Unexpected gateway request.");
            };
        });

        try (var tasks = new AgentTaskService(runner, 2)) {
            var first = tasks.submit("owner", "First prompt");
            var failed = tasks.submit("owner", "Failed prompt");
            var next = tasks.submit("owner", "Next prompt");

            assertThat(first.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).isEqualTo("First answer");
            assertThatThrownBy(() -> failed.result().toCompletableFuture().get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasRootCauseInstanceOf(LlmClientException.class);
            assertThat(next.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).isEqualTo("Next answer");
            assertThat(requests.get(2).messages()).containsExactly(
                    new Message("user", "First prompt"),
                    new Message("assistant", "First answer"),
                    new Message("user", "Next prompt"));
        }
    }

    @Test
    void savesThePendingTurnWhenStorageRecoversBeforeProcessingAnotherPrompt() throws Exception {
        Path directory = workspace.resolve("sessions");
        var store = new JsonConversationStore(directory, JsonMapper.builder().build());
        var requests = new CopyOnWriteArrayList<ChatCompletionRequest>();
        var runner = runner(request -> {
            requests.add(request);
            if (requests.size() == 1) {
                try {
                    Files.writeString(directory, "Temporarily blocks the session directory");
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
                return reply("First answer");
            }
            assertThat(store.load("owner").copyMessages()).containsExactly(
                    new Message("user", "First prompt"), new Message("assistant", "First answer"));
            return reply("Second answer");
        });

        try (var tasks = new AgentTaskService(runner, 2, store)) {
            var first = tasks.submit("owner", "First prompt");
            assertThatThrownBy(() -> first.result().toCompletableFuture().get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasRootCauseInstanceOf(IOException.class);
            Files.delete(directory);

            var second = tasks.submit("owner", "Second prompt");
            assertThat(second.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).isEqualTo("Second answer");
            assertThat(requests).hasSize(2);
            assertThat(store.load("owner").copyMessages()).containsExactly(
                    new Message("user", "First prompt"), new Message("assistant", "First answer"),
                    new Message("user", "Second prompt"), new Message("assistant", "Second answer"));
        }
    }

    private AgentRunner runner(LiteLlmApi gateway) throws IOException {
        return new AgentRunner(new LlmClient(gateway), "agent-model", JsonMapper.builder().build(),
                List.of(), 1, new AgentsMdLoader(workspace), new SkillsMdLoader(workspace));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting to finish the first task.");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting to finish the first task.", ex);
        }
    }

    private static ChatCompletionResponse reply(String text) {
        return new ChatCompletionResponse(List.of(new ChatCompletionResponse.Choice(
                new ChatCompletionResponse.Message(text))));
    }
}
