package io.github.makimma;

import com.sun.net.httpserver.HttpServer;
import io.github.makimma.dto.ToolCall;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import io.github.makimma.mcp.McpTestServer;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class MainMcpTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void mainRestoresCliPromptsAndMcpResultsAfterRestart(@TempDir Path sessions) throws IOException {
        var requests = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        var gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        gateway.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                try {
                    var request = JSON.readTree(exchange.getRequestBody());
                    var body = JSON.writeValueAsBytes(gatewayReply(request, requests.incrementAndGet()));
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
        try (var mcp = new McpTestServer(0, false)) {
            int port = gateway.getAddress().getPort();
            String output = runMain(port, mcp, sessions, """
                    Remember code ORION-27
                    Echo the text
                    Check the error
                    /exit
                    """);
            assertThat(requests.get()).isEqualTo(5);
            output += runMain(port, mcp, sessions, "Recall the code and the first echo result\n/exit\n");
            if (failure.get() != null) {
                throw new AssertionError("Unexpected LiteLLM request.", failure.get());
            }
            assertThat(requests.get()).isEqualTo(6);
            assertThat(output).containsSubsequence(
                    "Could not load tools from MCP server missing. MCP returned HTTP 404.",
                    "Code saved", "Echo complete", "Echo failed", "Session code: ORION-27",
                    "Earlier result: MCP-ECHO: Привет из CLI");
            assertThat(output.lines().filter(line -> line.contains("MCP tools/call echo"))).hasSize(2);
        } finally {
            gateway.stop(0);
        }
    }

    private static ChatCompletionResponse gatewayReply(JsonNode request, int index) {
        var tools = new ArrayList<String>();
        for (var tool : request.path("tools")) {
            var definition = tool.path("function");
            String name = definition.path("name").asString();
            tools.add(name);
            if ("mcp_test_echo".equals(name)) {
                assertThat(definition.path("parameters").path("required").path(0).asString()).isEqualTo("text");
            }
        }
        assertThat(tools).containsExactlyInAnyOrder("read_file", "edit_file", "list_tree", "mcp_test_echo");
        var messages = request.path("messages");
        var lastMessage = messages.get(messages.size() - 1);
        return switch (index) {
            case 1 -> reply(new ChatCompletionResponse.Message("Code saved"));
            case 2 -> toolCall("echo-ok", "Привет из CLI");
            case 3 -> {
                assertToolResult(lastMessage, "echo-ok", "MCP-ECHO: Привет из CLI");
                yield reply(new ChatCompletionResponse.Message("Echo complete"));
            }
            case 4 -> toolCall("echo-error", "fail");
            case 5 -> {
                assertToolResult(lastMessage, "echo-error", "Error: Echo rejected the test input.");
                yield reply(new ChatCompletionResponse.Message("Echo failed"));
            }
            case 6 -> {
                var history = messages.valueStream().filter(message -> !"system".equals(message.path("role").asString()))
                        .toList();
                assertThat(history).extracting(message -> message.path("role").asString()).containsExactly(
                        "user", "assistant", "user", "assistant", "tool", "assistant",
                        "user", "assistant", "tool", "assistant", "user");
                assertThat(history.stream().filter(message -> "user".equals(message.path("role").asString())))
                        .extracting(message -> message.path("content").asString()).containsExactly(
                                "Remember code ORION-27", "Echo the text", "Check the error",
                                "Recall the code and the first echo result");
                String originalPrompt = history.getFirst().path("content").asString();
                assertThat(originalPrompt).isEqualTo("Remember code ORION-27");
                assertThat(history.get(1).path("content").asString()).isEqualTo("Code saved");
                var earlierCall = history.get(3).path("tool_calls").path(0);
                assertThat(earlierCall.path("id").asString()).isEqualTo("echo-ok");
                var earlierResult = history.get(4);
                assertToolResult(earlierResult, "echo-ok", "MCP-ECHO: Привет из CLI");
                assertToolResult(history.get(8), "echo-error", "Error: Echo rejected the test input.");
                assertThat(lastMessage.path("content").asString()).isEqualTo("Recall the code and the first echo result");
                yield reply(new ChatCompletionResponse.Message("Session code: " + originalPrompt.substring("Remember code ".length())
                        + ". Earlier result: " + earlierResult.path("content").asString()));
            }
            default -> throw new AssertionError("Unexpected gateway request count.");
        };
    }

    private static void assertToolResult(JsonNode result, String id, String content) {
        assertThat(result.path("role").asString()).isEqualTo("tool");
        assertThat(result.path("tool_call_id").asString()).isEqualTo(id);
        assertThat(result.path("content").asString()).isEqualTo(content);
    }

    private static ChatCompletionResponse toolCall(String id, String text) {
        var arguments = JSON.createObjectNode().put("text", text).toString();
        return reply(new ChatCompletionResponse.Message(null, List.of(
                new ToolCall(id, "function", new ToolCall.FunctionCall("mcp_test_echo", arguments)))));
    }

    private static ChatCompletionResponse reply(ChatCompletionResponse.Message message) {
        return new ChatCompletionResponse(List.of(new ChatCompletionResponse.Choice(message)));
    }

    private static String runMain(int gatewayPort, McpTestServer mcp, Path sessions, String input) throws IOException {
        var originalInput = System.in;
        var originalOutput = System.out;
        var originalError = System.err;
        var captured = new ByteArrayOutputStream();
        try (var output = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            System.setOut(output);
            System.setErr(output);
            Main.main(new String[]{
                    "--llm.base-url=http://127.0.0.1:" + gatewayPort, "--llm.master-key=mcp-integration-test",
                    "--llm.model=agent-model", "--spring.main.banner-mode=off", "--logging.level.root=off",
                    "--agent.sessions.directory=" + sessions,
                    "--mcp.servers.test.url=" + mcp.endpoint(), "--mcp.servers.missing.url=" + mcp.endpoint() + "/missing"
            });
        } finally {
            System.setIn(originalInput);
            System.setOut(originalOutput);
            System.setErr(originalError);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }
}
