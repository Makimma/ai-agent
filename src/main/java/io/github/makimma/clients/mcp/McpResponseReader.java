package io.github.makimma.clients.mcp;

import io.github.makimma.exceptions.McpClientException;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

final class McpResponseReader {
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;

    private final JsonMapper jsonMapper;

    McpResponseReader(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    JsonNode read(ResponseEntity<InputStream> response, long id) throws IOException {
        var body = response.getBody();
        try (var input = body != null ? body : InputStream.nullInputStream()) {
            return readResponse(response.getStatusCode(), response.getHeaders().getContentType(), input, id);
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
        var reader = new BufferedReader(new InputStreamReader(new LimitedEventStream(input),
                StandardCharsets.UTF_8.newDecoder()));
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
