package io.github.makimma.clients.mcp;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.io.InputStream;
import java.net.URI;

@HttpExchange(contentType = MediaType.APPLICATION_JSON_VALUE,
        accept = {MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_EVENT_STREAM_VALUE})
public interface McpApi {
    @PostExchange
    ResponseEntity<InputStream> send(
            URI endpoint,
            @RequestHeader("MCP-Protocol-Version") String protocolVersion,
            @RequestHeader("Mcp-Method") String method,
            @RequestHeader(name = "Mcp-Name", required = false) String name,
            @RequestBody byte[] message);
}
