package io.github.makimma.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;

public final class McpTestServer implements AutoCloseable {
    private static final String VERSION = "2026-07-28";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final boolean streamCalls;

    public McpTestServer(int port, boolean streamCalls) throws IOException {
        this.streamCalls = streamCalls;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/mcp", this::handle);
        server.start();
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        try (var server = new McpTestServer(8081, Arrays.asList(args).contains("--sse"))) {
            System.out.println("MCP echo server listening at " + server.endpoint());
            new CountDownLatch(1).await();
        }
    }

    public URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"/mcp".equals(exchange.getRequestURI().getPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "POST");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            if (exchange.getRequestHeaders().containsKey("Origin")) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            var request = JSON.readTree(exchange.getRequestBody());
            String method = request.path("method").asString();
            var parameters = request.path("params");
            var metadata = parameters.path("_meta");
            var response = JSON.createObjectNode().put("jsonrpc", "2.0");
            response.set("id", request.get("id"));

            var headers = exchange.getRequestHeaders();
            if (headers.containsKey("Authorization")) {
                error(exchange, response, 400, -32600, "The local test server does not require credentials.");
                return;
            }
            if (!VERSION.equals(metadata.path("io.modelcontextprotocol/protocolVersion").asString())) {
                response.putObject("error").put("code", -32022).put("message", "Unsupported protocol version")
                        .putObject("data").putArray("supported").add(VERSION);
                send(exchange, 400, response, false);
                return;
            }
            if (!VERSION.equals(headers.getFirst("MCP-Protocol-Version"))
                    || !method.equals(headers.getFirst("Mcp-Method"))
                    || ("tools/call".equals(method)
                    && !parameters.path("name").asString().equals(headers.getFirst("Mcp-Name")))
                    || !metadata.path("io.modelcontextprotocol/clientCapabilities").isObject()) {
                error(exchange, response, 400, -32020, "Missing or inconsistent MCP metadata.");
                return;
            }
            System.out.println("MCP " + method + ("tools/call".equals(method) ? " " + parameters.path("name").asString() : ""));
            switch (method) {
                case "server/discover" -> {
                    var result = response.putObject("result").put("resultType", "complete");
                    result.putArray("supportedVersions").add(VERSION);
                    result.putObject("capabilities").putObject("tools");
                    result.putObject("_meta").putObject("io.modelcontextprotocol/serverInfo")
                            .put("name", "agent-echo-test").put("version", "1.0");
                    send(exchange, 200, response, false);
                }
                case "tools/list" -> {
                    var tool = response.putObject("result").put("resultType", "complete").putArray("tools")
                            .addObject().put("name", "echo").put("description", "Echo text using the MCP test server.");
                    var schema = tool.putObject("inputSchema").put("type", "object");
                    schema.putObject("properties").putObject("text").put("type", "string");
                    schema.putArray("required").add("text");
                    send(exchange, 200, response, false);
                }
                case "tools/call" -> echo(exchange, parameters, response);
                default -> error(exchange, response, 404, -32601, "Method not found.");
            }
        } catch (JacksonException ex) {
            throw new IOException("Invalid MCP test request.", ex);
        }
    }

    private void echo(HttpExchange exchange, JsonNode parameters, ObjectNode response) throws IOException {
        if (!"echo".equals(parameters.path("name").asString())) {
            error(exchange, response, 400, -32602, "Unknown tool.");
            return;
        }
        var text = parameters.path("arguments").path("text");
        boolean failed = !text.isString() || "fail".equals(text.asString());
        var result = response.putObject("result").put("resultType", "complete").put("isError", failed);
        result.putArray("content").addObject().put("type", "text")
                .put("text", failed ? "Echo rejected the test input." : "MCP-ECHO: " + text.stringValue());
        send(exchange, 200, response, streamCalls);
    }

    private static void error(HttpExchange exchange, ObjectNode response, int status, int code, String message)
            throws IOException {
        response.putObject("error").put("code", code).put("message", message);
        send(exchange, status, response, false);
    }

    private static void send(HttpExchange exchange, int status, ObjectNode response, boolean stream) throws IOException {
        if (stream) {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            exchange.sendResponseHeaders(status, 0);
            String events = """
                    : ready

                    data: {"jsonrpc":"2.0","method":"notifications/message","params":{"level":"info","data":"running"}}

                    """ + "event: message\ndata: " + JSON.writeValueAsString(response) + "\n\n";
            exchange.getResponseBody().write(events.getBytes(StandardCharsets.UTF_8));
        } else {
            byte[] body = JSON.writeValueAsBytes(response);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
