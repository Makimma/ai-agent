package io.github.makimma;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.makimma.dto.ToolCall;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import io.github.makimma.dto.responses.ChatCompletionResponse.Message;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class MainMemoryTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TOKEN = "123456:test-token";
    private static final long OWNER_ID = 987654321L;
    private static final String MODEL = "test-embedding";
    private static final String FACT = "Предпочитаю созвоны после 14:00.";
    private static final String OTHER_FACT = "Люблю зелёный чай.";
    private static final String FAILED_FACT = "Пью кофе без сахара.";
    private static final String TELEGRAM_PROMPT = "Запомни: " + FACT + " " + OTHER_FACT + " " + FAILED_FACT;
    private static final String TELEGRAM_REPLY = "Сохранил первые два факта. Третий сохранить не удалось.";
    private static final String CLI_PROMPT = "На какое время лучше назначить встречу со мной?";
    private static final String SEARCH_QUERY = "Удобное время для встреч";

    @Test
    @Timeout(45)
    void findsTheTelegramFactInANewCliSessionAfterRestart(@TempDir Path temp) throws Exception {
        var chatRequests = new CopyOnWriteArrayList<JsonNode>();
        var embeddingInputs = new CopyOnWriteArrayList<String>();
        var chatTraceParents = new CopyOnWriteArrayList<String>();
        var embeddingTraceParents = new CopyOnWriteArrayList<String>();
        var telegramReplies = new LinkedBlockingQueue<String>();
        var delivered = new AtomicBoolean();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                chatRequests.add(request);
                chatTraceParents.add(exchange.getRequestHeaders().getFirst("traceparent"));
                exchange.getResponseHeaders().set("x-litellm-call-id", "chat-" + chatRequests.size());
                respond(exchange, 200, chatReply(chatRequests.size(), request.path("messages")));
            }
        });
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                String input = request.path("input").asString();
                embeddingInputs.add(input);
                embeddingTraceParents.add(exchange.getRequestHeaders().getFirst("traceparent"));
                exchange.getResponseHeaders().set("x-litellm-call-id", "embed-" + embeddingInputs.size());
                if (!MODEL.equals(request.path("model").asString())
                        || !"Bearer main-memory-test".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    respond(exchange, 400, Map.of("error", "Unexpected embedding route or key"));
                } else if (FAILED_FACT.equals(input)) {
                    respond(exchange, 503, Map.of("error", "Embeddings unavailable"));
                } else {
                    var vector = switch (input) {
                        case FACT -> List.of(10, 0);
                        case OTHER_FACT -> List.of(0, 5);
                        case SEARCH_QUERY -> List.of(2, 1);
                        default -> List.of(0, 0);
                    };
                    respond(exchange, 200, Map.of("object", "list", "model", "test-provider/v1", "data",
                            List.of(Map.of("object", "embedding", "index", 0, "embedding", vector)),
                            "usage", Map.of("prompt_tokens", 9, "completion_tokens", 0, "total_tokens", 9)));
                }
            }
        });
        server.createContext("/bot" + TOKEN + "/getUpdates", exchange -> {
            try (exchange) {
                var updates = delivered.getAndSet(true) ? List.of() : List.of(telegramUpdate());
                respond(exchange, 200, Map.of("ok", true, "result", updates));
            }
        });
        server.createContext("/bot" + TOKEN + "/sendMessage", exchange -> {
            try (exchange) {
                String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                respond(exchange, 200, Map.of("ok", true, "result", Map.of("message_id", 1)));
                telegramReplies.add(URLDecoder.decode(form, StandardCharsets.UTF_8));
            }
        });

        Path memory = temp.resolve("memory");
        Path telegramSessions = temp.resolve("telegram-sessions");
        Path cliSessions = temp.resolve("cli-sessions");
        var originalInput = System.in;
        var originalOutput = System.out;
        var captured = new ByteArrayOutputStream();
        try (var handlers = Executors.newVirtualThreadPerTaskExecutor();
             var application = Executors.newSingleThreadExecutor();
             var input = new PipedInputStream();
             var commands = new PipedOutputStream(input);
             var output = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            server.setExecutor(handlers);
            server.start();
            try {
                String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
                System.setIn(input);
                var firstRun = application.submit(() -> {
                    runMain(baseUrl, memory, telegramSessions,
                            "--agent.telegram.enabled=true", "--agent.telegram.api-url=" + baseUrl,
                            "--agent.telegram.token=" + TOKEN, "--agent.telegram.owner-id=" + OWNER_ID);
                    return null;
                });
                assertThat(telegramReplies.poll(12, TimeUnit.SECONDS)).contains("chat_id=" + OWNER_ID, TELEGRAM_REPLY);
                var stored = JSON.readTree(Files.readAllBytes(memory.resolve("owner.json")));
                assertThat(stored.path("schemaVersion").intValue()).isEqualTo(1);
                assertThat(stored.path("embeddingModel").asString()).isEqualTo(MODEL);
                assertThat(stored.path("entries").valueStream().map(entry -> entry.path("text").asString()))
                        .containsExactly(OTHER_FACT, FACT);
                commands.write("/exit\n".getBytes(StandardCharsets.UTF_8));
                commands.flush();
                firstRun.get(12, TimeUnit.SECONDS);

                assertThat(cliSessions).doesNotExist();
                System.setIn(new ByteArrayInputStream((CLI_PROMPT + "\n/exit\n").getBytes(StandardCharsets.UTF_8)));
                System.setOut(output);
                runMain(baseUrl, memory, cliSessions);
                assertThat(captured.toString(StandardCharsets.UTF_8)).contains(FACT, "\"operation\":\"embedding\"",
                        "\"model_alias\":\"" + MODEL + "\"", "\"prompt_tokens\":9", "\"completion_tokens\":0",
                        "\"litellm_call_id\":\"embed-4\"", "\"taskId\":", "\"traceId\":");
            } finally {
                server.stop(0);
            }
        } finally {
            System.setIn(originalInput);
            System.setOut(originalOutput);
        }

        assertThat(embeddingInputs).containsExactly(OTHER_FACT, FACT, FAILED_FACT, SEARCH_QUERY);
        assertThat(chatRequests).hasSize(4);
        var chatTraceIds = chatTraceParents.stream().map(MainMemoryTest::traceId).toList();
        String telegramTraceId = chatTraceIds.get(0);
        String cliTraceId = chatTraceIds.get(2);
        assertThat(telegramTraceId).isNotEqualTo(cliTraceId);
        assertThat(chatTraceIds).containsExactly(telegramTraceId, telegramTraceId, cliTraceId, cliTraceId);
        assertThat(embeddingTraceParents.stream().map(MainMemoryTest::traceId))
                .containsExactly(telegramTraceId, telegramTraceId, telegramTraceId, cliTraceId);
        var toolNames = chatRequests.getFirst().path("tools").valueStream()
                .map(tool -> tool.path("function").path("name").asString());
        assertThat(toolNames).contains("memory_save", "memory_search");
        assertThat(chatRequests.getFirst().path("messages").valueStream()
                .filter(message -> "user".equals(message.path("role").asString()))
                .map(message -> message.path("content").asString())).containsExactly(TELEGRAM_PROMPT);
        var saved = chatRequests.get(1).path("messages");
        var original = JSON.readTree(toolResult(saved, "save-fact"));
        var duplicate = JSON.readTree(toolResult(saved, "save-duplicate"));
        assertThat(original.path("created").asBoolean()).isTrue();
        assertThat(duplicate.path("created").asBoolean()).isFalse();
        assertThat(duplicate.path("id")).isEqualTo(original.path("id"));
        assertThat(toolResult(saved, "save-failed")).isEqualTo("Error: LiteLLM embeddings returned HTTP 503");

        assertThat(chatRequests.get(2).path("messages").valueStream()
                .filter(message -> !"system".equals(message.path("role").asString()))
                .map(message -> message.path("content").asString())).containsExactly(CLI_PROMPT);
        var matches = JSON.readTree(toolResult(chatRequests.get(3).path("messages"), "search")).path("matches");
        assertThat(matches.valueStream().map(match -> match.path("text").asString())).containsExactly(FACT, OTHER_FACT);
        assertThat(matches.get(0).path("score").asDouble()).isGreaterThan(matches.get(1).path("score").asDouble());
    }

    private static String traceId(String traceParent) {
        assertThat(traceParent).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f][13579bdf]");
        return traceParent.split("-")[1];
    }

    private static void runMain(String baseUrl, Path memory, Path sessions, String... extraArguments) throws IOException {
        var arguments = new ArrayList<>(List.of("--spring.config.location=optional:classpath:/memory-test.yaml",
                "--llm.base-url=" + baseUrl, "--llm.api-key=main-memory-test", "--llm.model=agent-model",
                "--logging.structured.format.console=logstash",
                "--logging.level.io.github.makimma.clients.llm.LiteLlmResponses=info",
                "--management.tracing.sampling.probability=1.0", "--management.tracing.export.otlp.enabled=false",
                "--spring.main.banner-mode=off", "--logging.level.root=off", "--agent.sessions.directory=" + sessions,
                "--agent.memory.enabled=true", "--agent.memory.directory=" + memory, "--agent.memory.embedding-model=" + MODEL));
        arguments.addAll(List.of(extraArguments));
        Main.main(arguments.toArray(String[]::new));
    }

    private static ChatCompletionResponse chatReply(int requestNumber, JsonNode messages) {
        var message = switch (requestNumber) {
            case 1 -> new Message(null, List.of(saveCall("save-other", OTHER_FACT), saveCall("save-fact", FACT),
                    saveCall("save-duplicate", FACT), saveCall("save-failed", FAILED_FACT)));
            case 2 -> new Message(TELEGRAM_REPLY);
            case 3 -> new Message(null, List.of(new ToolCall("search", "function",
                    new ToolCall.FunctionCall("memory_search", JSON.writeValueAsString(Map.of("query", SEARCH_QUERY))))));
            case 4 -> {
                var matches = JSON.readTree(toolResult(messages, "search")).path("matches");
                yield new Message(matches.path(0).path("text").asString("No matching memory found."));
            }
            default -> new Message("Unexpected chat request.");
        };
        return new ChatCompletionResponse(List.of(new ChatCompletionResponse.Choice(
                message, message.toolCalls() == null ? "stop" : "tool_calls")));
    }

    private static ToolCall saveCall(String id, String text) {
        return new ToolCall(id, "function",
                new ToolCall.FunctionCall("memory_save", JSON.writeValueAsString(Map.of("text", text))));
    }

    private static String toolResult(JsonNode messages, String id) {
        return messages.valueStream()
                .filter(message -> id.equals(message.path("tool_call_id").asString()))
                .findFirst().orElseThrow().path("content").asString();
    }

    private static JsonNode telegramUpdate() {
        var update = JSON.createObjectNode().put("update_id", 1);
        var message = update.putObject("message").put("message_id", 1).put("date", 1700000000)
                .put("text", TELEGRAM_PROMPT);
        message.putObject("from").put("id", OWNER_ID).put("first_name", "Tester").put("is_bot", false);
        message.putObject("chat").put("id", OWNER_ID).put("type", "private");
        return update;
    }

    private static void respond(HttpExchange exchange, int status, Object reply) throws IOException {
        byte[] body = JSON.writeValueAsBytes(reply);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }
}
