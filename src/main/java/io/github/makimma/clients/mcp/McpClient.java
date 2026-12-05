package io.github.makimma.clients.mcp;

import io.github.makimma.exceptions.McpClientException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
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
    private static final int MAX_TOOL_PAGES = 100;

    private final URI endpoint;
    private final JsonMapper jsonMapper;
    private final McpApi api;
    private final McpResponseReader responseReader;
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
        this.responseReader = new McpResponseReader(jsonMapper);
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
            return responseReader.read(response, id);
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

    private static String headerValue(String name) {
        if (name.codePoints().allMatch(character -> character >= 0x21 && character <= 0x7e)
                && !(name.startsWith("=?base64?") && name.endsWith("?="))) {
            return name;
        }
        return "=?base64?" + Base64.getEncoder().encodeToString(name.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    public record RemoteTool(String name, String description, JsonNode inputSchema) {
    }
}
