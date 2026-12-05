package io.github.makimma;

import com.sun.net.httpserver.HttpServer;
import io.github.makimma.dto.ToolCall;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import io.github.makimma.mcp.McpTestServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class MainMcpTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void mainDiscoversMcpToolsAndKeepsTheCliRunningAfterAToolError() throws IOException {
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
            String output = runMain(gateway.getAddress().getPort(), mcp);
            if (failure.get() != null) {
                throw new AssertionError("Unexpected LiteLLM request.", failure.get());
            }
            assertThat(requests.get()).isEqualTo(5);
            assertThat(output).contains(
                    "Could not load tools from MCP server missing. MCP returned HTTP 404.",
                    "MCP-ECHO: Привет из CLI", "Echo failed", "CLI still works");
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
        return switch (index) {
            case 1 -> toolCall("echo-ok", "Привет из CLI");
            case 2 -> {
                assertToolResult(messages, "echo-ok", "MCP-ECHO: Привет из CLI");
                yield reply(new ChatCompletionResponse.Message("MCP-ECHO: Привет из CLI"));
            }
            case 3 -> toolCall("echo-error", "fail");
            case 4 -> {
                assertToolResult(messages, "echo-error", "Error: Echo rejected the test input.");
                yield reply(new ChatCompletionResponse.Message("Echo failed"));
            }
            case 5 -> {
                var user = messages.get(messages.size() - 1);
                assertThat(user.path("role").asString()).isEqualTo("user");
                assertThat(user.path("content").asString()).isEqualTo("Check CLI");
                yield reply(new ChatCompletionResponse.Message("CLI still works"));
            }
            default -> throw new AssertionError("Unexpected gateway request count.");
        };
    }

    private static void assertToolResult(JsonNode messages, String id, String content) {
        var result = messages.get(messages.size() - 1);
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

    private static String runMain(int gatewayPort, McpTestServer mcp) throws IOException {
        var originalInput = System.in;
        var originalOutput = System.out;
        var originalError = System.err;
        var captured = new ByteArrayOutputStream();
        try (var output = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            var input = "Echo the text\nCheck the error\nCheck CLI\n/exit\n";
            System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            System.setOut(output);
            System.setErr(output);
            Main.main(new String[]{
                    "--llm.base-url=http://127.0.0.1:" + gatewayPort, "--llm.master-key=mcp-integration-test",
                    "--llm.model=agent-model", "--spring.main.banner-mode=off", "--logging.level.root=off",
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
