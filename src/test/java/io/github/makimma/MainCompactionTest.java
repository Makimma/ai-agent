package io.github.makimma;

import com.sun.net.httpserver.HttpServer;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class MainCompactionTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String OLD = "Remember the code ORION-27. " + "old notes ".repeat(145);
    private static final String RECENT = "The current task is to verify the CLI.";
    private static final String RECALL = "Recall the session code. " + "current notes ".repeat(85);
    private static final String AFTER_RESTART = "What code were we discussing?";
    private static final String SUMMARY = "The user asked to remember the session code ORION-27.";

    @Test
    void restoresTheCompactedSummaryAfterRestart(@TempDir Path sessions) throws IOException {
        var requests = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        var gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        gateway.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                try {
                    byte[] requestBody = exchange.getRequestBody().readAllBytes();
                    var request = JSON.readTree(requestBody);
                    assertThat(requestBody.length + request.path("max_completion_tokens").intValue() + 128)
                            .isLessThanOrEqualTo(4200);
                    byte[] body = JSON.writeValueAsBytes(gatewayReply(request, requests.incrementAndGet()));
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } catch (Throwable ex) {
                    failure.set(ex);
                    exchange.sendResponseHeaders(500, -1);
                }
            }
        });
        gateway.start();
        try {
            int port = gateway.getAddress().getPort();
            String output = runMain(port, sessions, OLD, RECENT, RECALL.stripTrailing());
            assertThat(requests.get()).isEqualTo(4);
            output += runMain(port, sessions, AFTER_RESTART);
            if (failure.get() != null) {
                throw new AssertionError("Unexpected LiteLLM request.", failure.get());
            }
            assertThat(requests.get()).isEqualTo(5);
            assertThat(output).contains("Code saved.", "Task saved.", "The code is ORION-27.", "Restored ORION-27.");
        } finally {
            gateway.stop(0);
        }
    }

    private static ChatCompletionResponse gatewayReply(JsonNode request, int index) {
        var messages = request.path("messages");
        return switch (index) {
            case 1 -> reply("Code saved.");
            case 2 -> reply("Task saved.");
            case 3 -> {
                assertThat(request.has("tools")).isFalse();
                assertThat(request.path("max_completion_tokens").intValue()).isEqualTo(256);
                var transcript = JSON.readTree(messages.path(1).path("content").asString());
                var completedTurns = transcript.path("completed_turns");
                assertThat(completedTurns.size()).isEqualTo(1);
                assertThat(completedTurns.path(0).path(0).path("content").asString()).startsWith("Remember the code ORION-27.");
                assertThat(completedTurns.path(0).path(1).path("content").asString()).isEqualTo("Code saved.");
                yield reply(SUMMARY);
            }
            case 4 -> {
                var history = messages.valueStream().filter(message -> !"system".equals(message.path("role").asString()))
                        .toList();
                assertThat(history).extracting(message -> message.path("content").asString()).containsExactly(
                        "Summary of earlier conversation turns:\n" + SUMMARY,
                        RECENT, "Task saved.", RECALL.stripTrailing());
                assertThat(request.path("tools").isArray()).isTrue();
                yield reply("The code is ORION-27.");
            }
            case 5 -> {
                var history = messages.valueStream().filter(message -> !"system".equals(message.path("role").asString()))
                        .toList();
                assertThat(history).extracting(message -> message.path("content").asString()).containsExactly(
                        "Summary of earlier conversation turns:\n" + SUMMARY,
                        RECENT, "Task saved.", RECALL.stripTrailing(), "The code is ORION-27.", AFTER_RESTART);
                yield reply("Restored ORION-27.");
            }
            default -> throw new AssertionError("Unexpected gateway request count.");
        };
    }

    private static ChatCompletionResponse reply(String text) {
        return new ChatCompletionResponse(List.of(new ChatCompletionResponse.Choice(
                new ChatCompletionResponse.Message(text), "stop")));
    }

    private static String runMain(int gatewayPort, Path sessions, String... prompts) throws IOException {
        var originalInput = System.in;
        var originalOutput = System.out;
        var captured = new ByteArrayOutputStream();
        try (var output = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            var input = String.join("\n", prompts) + "\n/exit\n";
            System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            System.setOut(output);
            Main.main(new String[]{
                    "--spring.config.location=optional:classpath:/compaction-test.yaml",
                    "--llm.base-url=http://127.0.0.1:" + gatewayPort, "--llm.master-key=compaction-integration-test",
                    "--llm.model=agent-model", "--spring.main.banner-mode=off", "--logging.level.root=off",
                    "--agent.sessions.directory=" + sessions,
                    "--agent.context.window-tokens=4200", "--agent.context.max-completion-tokens=256",
                    "--agent.context.safety-margin-tokens=128", "--agent.context.summary-tokens=256",
                    "--agent.context.recent-turns=1"
            });
        } finally {
            System.setIn(originalInput);
            System.setOut(originalOutput);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }
}
