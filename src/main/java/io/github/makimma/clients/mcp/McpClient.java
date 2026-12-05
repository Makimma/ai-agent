package io.github.makimma.clients.mcp;

import io.github.makimma.exceptions.McpClientException;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public final class McpClient {
    public static final String PROTOCOL_VERSION = "2026-07-28";
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_TOOL_PAGES = 100;

    private final URI endpoint;
    private final JsonMapper jsonMapper;
    private final McpApi api;
    private final AtomicLong requestIds = new AtomicLong();

    public McpClient(URI endpoint, JsonMapper jsonMapper, McpApi api) {
        if (endpoint == null || endpoint.getHost() == null || endpoint.getUserInfo() != null
                || endpoint.getFragment() != null || !("http".equalsIgnoreCase(endpoint.getScheme())
                || "https".equalsIgnoreCase(endpoint.getScheme()))) {
            throw new IllegalArgumentException("The MCP endpoint must be an HTTP or HTTPS URL.");
        }

        this.endpoint = endpoint;
        this.jsonMapper = jsonMapper;
        this.api = api;
    }

    public List<RemoteTool> listTools() {
        var tools = new ArrayList<RemoteTool>();
        var cursors = new HashSet<String>();
        var parameters = jsonMapper.createObjectNode();
        for (int page = 0; page < MAX_TOOL_PAGES; page++) {
            var result = request("tools/list", parameters);
            var definitions = result.path("tools");
            if (!definitions.isArray()) {
                throw new McpClientException("MCP tools/list returned an invalid tool list.");
            }
            for (var definition : definitions) {
                var name = definition.path("name");
                var schema = definition.path("inputSchema");
                if (!name.isString() || name.stringValue().isBlank() || !schema.isObject()) {
                    throw new McpClientException("MCP tools/list returned an invalid tool definition.");
                }
                var description = definition.path("description");
                tools.add(new RemoteTool(name.stringValue(),
                        description.isString() ? description.stringValue() : name.stringValue(), schema));
            }
            var cursor = result.get("nextCursor");
            if (cursor == null || cursor.isNull()) {
                return List.copyOf(tools);
            }
            if (!cursor.isString() || !cursors.add(cursor.stringValue())) {
                throw new McpClientException("MCP tools/list returned an invalid or repeated cursor.");
            }
            parameters.put("cursor", cursor.stringValue());
        }
        throw new McpClientException("MCP tools/list exceeded the pagination limit.");
    }

    public JsonNode callTool(String name, JsonNode arguments) {
        var parameters = jsonMapper.createObjectNode().put("name", name);
        parameters.set("arguments", arguments);
        return request("tools/call", parameters);
    }

    private JsonNode request(String method, ObjectNode parameters) {
        long id = requestIds.incrementAndGet();
        var metadata = parameters.putObject("_meta");
        metadata.put("io.modelcontextprotocol/protocolVersion", PROTOCOL_VERSION);
        metadata.putObject("io.modelcontextprotocol/clientInfo").put("name", "ai-agent").put("version", "1.0");
        metadata.putObject("io.modelcontextprotocol/clientCapabilities");
        var message = jsonMapper.createObjectNode()
                .put("jsonrpc", "2.0").put("id", id).put("method", method);
        message.set("params", parameters);

        try {
            String name = "tools/call".equals(method) ? headerValue(parameters.path("name").stringValue()) : null;
            var response = api.send(endpoint, PROTOCOL_VERSION, method, name, jsonMapper.writeValueAsBytes(message));
            var body = response.getBody();
            try (var input = body != null ? body : InputStream.nullInputStream()) {
                return readResponse(response.getStatusCode(), response.getHeaders().getContentType(), input, id);
            }
        } catch (ResourceAccessException ex) {
            if (ex.getMostSpecificCause() instanceof SocketTimeoutException) {
                throw new McpClientException("MCP request timed out.", ex);
            }
            throw new McpClientException("Could not connect to the MCP server or read its response.", ex);
        } catch (SocketTimeoutException ex) {
            throw new McpClientException("MCP request timed out.", ex);
        } catch (IOException ex) {
            throw new McpClientException("Could not connect to the MCP server or read its response.", ex);
        } catch (RestClientException ex) {
            throw new McpClientException("MCP request failed.", ex);
        } catch (JacksonException ex) {
            throw new McpClientException("MCP exchanged invalid JSON.", ex);
        }
    }

    private JsonNode readResponse(HttpStatusCode status, MediaType contentType, InputStream input, long id)
            throws IOException {
        if (!status.is2xxSuccessful()) {
            if (contentType != null && MediaType.APPLICATION_JSON.isCompatibleWith(contentType)) {
                try {
                    var body = readJson(input);
                    if (body != null && body.path("error").isObject()) {
                        throw new McpClientException("MCP returned HTTP " + status.value() + ". "
                                + rpcError(body.path("error")));
                    }
                } catch (JacksonException ex) {
                    throw new McpClientException("MCP returned HTTP " + status.value() + " with invalid JSON.", ex);
                }
            }
            throw new McpClientException("MCP returned HTTP " + status.value() + ".");
        }

        if (contentType != null && MediaType.APPLICATION_JSON.isCompatibleWith(contentType)) {
            return result(readJson(input), id);
        }
        if (contentType != null && MediaType.TEXT_EVENT_STREAM.isCompatibleWith(contentType)) {
            return readEvents(input, id);
        }
        throw new McpClientException("MCP returned an unsupported response content type.");
    }

    private JsonNode readJson(InputStream input) throws IOException {
        byte[] body = input.readNBytes(MAX_RESPONSE_BYTES + 1);
        if (body.length > MAX_RESPONSE_BYTES) {
            throw new McpClientException("MCP response exceeded the size limit.");
        }
        return jsonMapper.readTree(body);
    }

    private JsonNode readEvents(InputStream input, long id) throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(new LimitedEventStream(input),
                StandardCharsets.UTF_8.newDecoder()))) {
            var data = new StringBuilder();
            boolean firstLine = true;
            for (String line; (line = reader.readLine()) != null; ) {
                if (firstLine && line.startsWith("\uFEFF")) {
                    line = line.substring(1);
                }
                firstLine = false;
                if (line.isEmpty() && !data.isEmpty()) {
                    var message = jsonMapper.readTree(data.toString());
                    data.setLength(0);
                    if (message != null && message.isObject() && "2.0".equals(message.path("jsonrpc").asString())
                            && message.path("method").isString() && !message.has("id")) {
                        continue;
                    }
                    return result(message, id);
                }
                if (line.startsWith("data:")) {
                    var value = line.substring(5);
                    data.append(value.startsWith(" ") ? value.substring(1) : value).append('\n');
                } else if ("data".equals(line)) {
                    data.append('\n');
                }
            }
        }
        throw new McpClientException("MCP event stream ended without a response.");
    }

    private static JsonNode result(JsonNode response, long id) {
        if (response == null || !response.isObject() || !"2.0".equals(response.path("jsonrpc").asString())) {
            throw new McpClientException("MCP returned an invalid JSON-RPC response.");
        }
        var responseId = response.path("id");
        if (!responseId.isIntegralNumber() || !responseId.canConvertToLong() || responseId.longValue() != id) {
            throw new McpClientException("MCP response ID did not match the request.");
        }
        if (response.path("error").isObject()) {
            throw new McpClientException(rpcError(response.path("error")));
        }
        var result = response.path("result");
        var type = result.path("resultType").asString();
        if ("input_required".equals(type)) {
            throw new McpClientException("The MCP server requested additional input.");
        }
        if (!result.isObject() || !"complete".equals(type)) {
            throw new McpClientException("MCP returned an invalid result.");
        }
        return result;
    }

    private static String rpcError(JsonNode error) {
        String message = error.path("message").asString("");
        return "MCP JSON-RPC error " + error.path("code").asString("unknown") + ". "
                + message.substring(0, Math.min(message.length(), 500));
    }

    private static String headerValue(String name) {
        if (name.codePoints().allMatch(character -> character >= 0x21 && character <= 0x7e)
                && !(name.startsWith("=?base64?") && name.endsWith("?="))) {
            return name;
        }
        return "=?base64?" + Base64.getEncoder().encodeToString(name.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    public record RemoteTool(String name, String description, JsonNode inputSchema) {
    }

    private static final class LimitedEventStream extends FilterInputStream {
        private int remaining = MAX_RESPONSE_BYTES;

        private LimitedEventStream(InputStream input) {
            super(input);
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = in.read(buffer, offset, Math.min(length, remaining + 1));
            if (count > remaining) {
                throw new McpClientException("MCP response exceeded the size limit.");
            }
            if (count > 0) {
                remaining -= count;
            }
            return count;
        }

        @Override
        public int read() throws IOException {
            int value = in.read();
            if (value >= 0 && --remaining < 0) {
                throw new McpClientException("MCP response exceeded the size limit.");
            }
            return value;
        }
    }
}
