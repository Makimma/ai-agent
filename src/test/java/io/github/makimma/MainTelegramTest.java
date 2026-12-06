package io.github.makimma;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MainTelegramTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long OWNER_ID = 5_000_000_001L;
    private static final String TEST_TOKEN = "123456:test-token";
    private static final String CLI_FIRST = "Remember the CLI code CLI-73A4";
    private static final String TELEGRAM_PROMPT = "Recall the CLI code and remember TG-28F1";
    private static final String CLI_LAST = "Recall the Telegram code";
    private static final String TELEGRAM_REPLY = "CLI code is CLI-73A4. Telegram code saved.";

    @Test
    @Timeout(45)
    void continuesTheSameDialogueFromCliToTelegramAndBackAcrossRestarts(@TempDir Path sessions) throws Exception {
        var updates = new LinkedBlockingQueue<JsonNode>();
        var telegramReplies = new LinkedBlockingQueue<Map<String, String>>();
        var requests = new AtomicInteger();
        var sendAttempts = new AtomicInteger();
        var updatesConfirmed = new CountDownLatch(1);
        var finishTelegramRequest = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                int requestNumber = requests.incrementAndGet();
                String answer = gatewayReply(request.path("messages"), requestNumber);
                if (requestNumber == 1) {
                    var message = update(72, OWNER_ID, OWNER_ID, "private", TELEGRAM_PROMPT);
                    updates.add(JSON.createArrayNode()
                            .add(update(70, 5_000_000_002L, 5_000_000_002L, "private", "Untrusted user"))
                            .add(update(71, OWNER_ID, -12L, "group", "Group message"))
                            .add(message)
                            .add(message));
                }
                if (requestNumber == 2) {
                    try {
                        if (!finishTelegramRequest.await(12, TimeUnit.SECONDS)) {
                            throw new IOException("Timed out waiting to finish the Telegram request.");
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                var completion = new ChatCompletionResponse(List.of(new ChatCompletionResponse.Choice(
                        new ChatCompletionResponse.Message(answer), "stop")));
                respond(exchange, JSON.writeValueAsBytes(completion));
            }
        });
        server.createContext("/bot" + TEST_TOKEN + "/getUpdates", exchange -> {
            try (exchange) {
                if ("73".equals(readForm(exchange).get("offset"))) {
                    updatesConfirmed.countDown();
                }
                JsonNode batch;
                try {
                    batch = updates.poll(150, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
                var reply = JSON.createObjectNode().put("ok", true);
                reply.set("result", batch != null ? batch : JSON.createArrayNode());
                respond(exchange, JSON.writeValueAsBytes(reply));
            }
        });
        server.createContext("/bot" + TEST_TOKEN + "/sendMessage", exchange -> {
            try (exchange) {
                var message = readForm(exchange);
                if (sendAttempts.incrementAndGet() == 1) {
                    var throttled = JSON.createObjectNode().put("ok", false).put("error_code", 429);
                    throttled.putObject("parameters").put("retry_after", 1);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    byte[] body = JSON.writeValueAsBytes(throttled);
                    exchange.sendResponseHeaders(429, body.length);
                    exchange.getResponseBody().write(body);
                    return;
                }
                telegramReplies.add(message);
                var reply = JSON.createObjectNode().put("ok", true);
                reply.putObject("result").put("message_id", 101);
                respond(exchange, JSON.writeValueAsBytes(reply));
            }
        });

        var originalInput = System.in;
        var originalOutput = System.out;
        var captured = new ByteArrayOutputStream();
        try (var handlers = Executors.newVirtualThreadPerTaskExecutor();
             var mainThread = Executors.newSingleThreadExecutor();
             var input = new PipedInputStream();
             var commands = new PipedOutputStream(input);
             var output = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            server.setExecutor(handlers);
            server.start();
            System.setOut(output);
            try {
                String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
                runCliOnce(baseUrl, sessions, CLI_FIRST);
                assertThat(requests.get()).isEqualTo(1);

                System.setIn(input);
                var run = mainThread.submit(() -> {
                    runMain(baseUrl, sessions,
                            "--agent.telegram.enabled=true", "--agent.telegram.api-url=" + baseUrl,
                            "--agent.telegram.token=" + TEST_TOKEN, "--agent.telegram.owner-id=" + OWNER_ID);
                    return null;
                });
                assertThat(updatesConfirmed.await(5, TimeUnit.SECONDS)).isTrue();

                writeLine(commands, "/exit");
                try {
                    assertThatThrownBy(() -> run.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                } finally {
                    finishTelegramRequest.countDown();
                }

                var telegramReply = telegramReplies.poll(12, TimeUnit.SECONDS);
                assertThat(telegramReply).containsEntry("chat_id", Long.toString(OWNER_ID))
                        .containsEntry("text", TELEGRAM_REPLY);
                run.get(12, TimeUnit.SECONDS);
                assertThat(requests.get()).isEqualTo(2);
                runCliOnce(baseUrl, sessions, CLI_LAST);
                assertThat(captured.toString(StandardCharsets.UTF_8))
                        .containsSubsequence("CLI code saved.", "Telegram code is TG-28F1.");
                assertThat(captured.toString(StandardCharsets.UTF_8)).doesNotContain(TELEGRAM_REPLY);
                assertThat(requests.get()).isEqualTo(3);
                assertThat(sendAttempts.get()).isEqualTo(2);
                assertThat(telegramReplies).isEmpty();
            } finally {
                finishTelegramRequest.countDown();
                server.stop(0);
            }
        } finally {
            System.setIn(originalInput);
            System.setOut(originalOutput);
        }
    }

    private static void runCliOnce(String baseUrl, Path sessions, String prompt) throws IOException {
        System.setIn(new ByteArrayInputStream((prompt + "\n/exit\n").getBytes(StandardCharsets.UTF_8)));
        runMain(baseUrl, sessions);
    }

    private static void runMain(String baseUrl, Path sessions, String... extraArguments) throws IOException {
        var args = new ArrayList<>(List.of("--spring.config.location=optional:classpath:/telegram-test.yaml",
                "--llm.base-url=" + baseUrl, "--llm.api-key=telegram-test", "--llm.model=agent-model",
                "--spring.main.banner-mode=off", "--logging.level.root=off", "--agent.sessions.directory=" + sessions));
        args.addAll(List.of(extraArguments));
        Main.main(args.toArray(String[]::new));
    }

    private static String gatewayReply(JsonNode messages, int requestNumber) {
        var history = messages.valueStream().filter(message -> !"system".equals(message.path("role").asString()))
                .map(message -> message.path("content").asString()).toList();
        return switch (requestNumber) {
            case 1 -> {
                assertThat(history).containsExactly(CLI_FIRST);
                yield "CLI code saved.";
            }
            case 2 -> {
                assertThat(history).containsExactly(CLI_FIRST, "CLI code saved.", TELEGRAM_PROMPT);
                yield TELEGRAM_REPLY;
            }
            case 3 -> {
                assertThat(history).containsExactly(CLI_FIRST, "CLI code saved.", TELEGRAM_PROMPT, TELEGRAM_REPLY, CLI_LAST);
                yield "Telegram code is TG-28F1.";
            }
            default -> throw new AssertionError("Unexpected gateway request count.");
        };
    }

    private static JsonNode update(int id, long senderId, long chatId, String chatType, String text) {
        var update = JSON.createObjectNode().put("update_id", id);
        var message = update.putObject("message").put("message_id", id).put("date", 1700000000).put("text", text);
        message.putObject("from").put("id", senderId).put("first_name", "Tester").put("is_bot", false);
        message.putObject("chat").put("id", chatId).put("type", chatType);
        return update;
    }

    private static Map<String, String> readForm(HttpExchange exchange) throws IOException {
        var fields = new HashMap<String, String>();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        for (String pair : body.split("&")) {
            var parts = pair.split("=", 2);
            fields.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                    URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return fields;
    }

    private static void respond(HttpExchange exchange, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    private static void writeLine(PipedOutputStream commands, String line) throws IOException {
        commands.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        commands.flush();
    }
}
