package io.github.makimma.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.makimma.clients.mcp.McpApi;
import io.github.makimma.clients.mcp.McpClient;
import io.github.makimma.configuration.McpConfiguration;
import io.github.makimma.exceptions.McpClientException;
import io.github.makimma.tools.ToolResult;
import io.github.makimma.tools.impl.McpTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpClientTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final McpApi API = new McpConfiguration().mcpApi();

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void discoversAndInvokesTheEchoToolInBothResponseFormats(boolean streamCalls) throws IOException {
        try (var server = new McpTestServer(0, streamCalls)) {
            var client = new McpClient(server.endpoint(), JSON, API);
            var definitions = client.listTools();
            assertThat(definitions).hasSize(1);
            var tool = new McpTool("test", client, definitions.getFirst());

            assertThat(tool.getDefinition().name()).isEqualTo("mcp_test_echo");
            assertThat(tool.getDefinition().parameters().path("required").path(0).asString()).isEqualTo("text");
            assertThat(tool.execute(JSON.createObjectNode().put("text", "Привет")))
                    .isEqualTo(ToolResult.success("MCP-ECHO: Привет"));
            assertThat(tool.execute(JSON.createObjectNode().put("text", "fail")))
                    .isEqualTo(ToolResult.failure("Echo rejected the test input."));
        }
    }

    @Test
    void returnsTheSseResultWhileTheStreamIsStillOpen() throws IOException {
        var closeStream = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                var response = JSON.createObjectNode().put("jsonrpc", "2.0");
                response.set("id", request.get("id"));
                response.putObject("result").put("resultType", "complete").putArray("tools");
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                var output = exchange.getResponseBody();
                String event = "data: " + JSON.writeValueAsString(response) + "\n\n";
                output.write(event.getBytes(StandardCharsets.UTF_8));
                output.flush();
                closeStream.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            assertThat(clientFor(server).listTools()).isEmpty();
        } finally {
            closeStream.countDown();
            server.stop(0);
        }
    }

    @Test
    void rejectsAResponseWithTheWrongJsonRpcId() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            try (exchange) {
                byte[] body = JSON.writeValueAsBytes(JSON.readTree("""
                        {"jsonrpc":"2.0","id":999,"result":{"resultType":"complete","tools":[]}}
                        """));
                sendJson(exchange, 200, body);
            }
        });
        server.start();
        try {
            assertThatThrownBy(() -> clientFor(server).listTools())
                    .isInstanceOf(McpClientException.class).hasMessageContaining("response ID");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void followsTheNextCursor() throws IOException {
        var requestCount = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                String cursor = request.path("params").path("cursor").asString("");
                requestCount.incrementAndGet();
                var response = JSON.createObjectNode().put("jsonrpc", "2.0");
                response.set("id", request.get("id"));
                var result = response.putObject("result").put("resultType", "complete");
                String toolName = cursor.isEmpty() ? "first" : "page-2".equals(cursor) ? "second" : "unexpected";
                result.putArray("tools").addObject().put("name", toolName)
                        .putObject("inputSchema").put("type", "object");
                if (cursor.isEmpty()) {
                    result.put("nextCursor", "page-2");
                }
                sendJson(exchange, 200, JSON.writeValueAsBytes(response));
            }
        });
        server.start();
        try {
            assertThat(clientFor(server).listTools()).extracting(McpClient.RemoteTool::name)
                    .containsExactly("first", "second");
            assertThat(requestCount.get()).isEqualTo(2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void turnsAnHttpJsonRpcErrorIntoAToolFailure() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                var response = JSON.createObjectNode().put("jsonrpc", "2.0");
                response.set("id", request.get("id"));
                response.putObject("error").put("code", -32602).put("message", "Invalid echo input.");
                sendJson(exchange, 400, JSON.writeValueAsBytes(response));
            }
        });
        server.start();
        try {
            var schema = JSON.createObjectNode().put("type", "object");
            var tool = new McpTool("test", clientFor(server), new McpClient.RemoteTool("echo", "Echo text.", schema));
            assertThat(tool.execute(JSON.createObjectNode())).isEqualTo(
                    ToolResult.failure("MCP returned HTTP 400. MCP JSON-RPC error -32602. Invalid echo input."));
        } finally {
            server.stop(0);
        }
    }

    private static McpClient clientFor(HttpServer server) {
        return new McpClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp"), JSON, API);
    }

    private static void sendJson(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }
}
