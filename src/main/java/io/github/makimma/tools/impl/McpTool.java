package io.github.makimma.tools.impl;

import io.github.makimma.clients.mcp.McpClient;
import io.github.makimma.clients.mcp.McpClient.RemoteTool;
import io.github.makimma.exceptions.McpClientException;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.ToolDefinition;
import io.github.makimma.tools.ToolResult;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HexFormat;

public final class McpTool implements Tool {
    private final McpClient client;
    private final String remoteName;
    private final ToolDefinition definition;

    public McpTool(String serverId, McpClient client, RemoteTool tool) {
        this.client = client;
        this.remoteName = tool.name();
        var name = ("mcp_" + serverId + "_" + remoteName).replaceAll("[^A-Za-z0-9_-]", "_");
        if (name.length() > 64) {
            name = name.substring(0, 55) + "_" + HexFormat.of().toHexDigits(name.hashCode());
        }
        this.definition = new ToolDefinition(name, tool.description(), tool.inputSchema());
    }

    @Override
    public ToolDefinition getDefinition() {
        return definition;
    }

    @Override
    public ToolResult execute(JsonNode arguments) {
        try {
            var result = client.callTool(remoteName, arguments);
            var blocks = result.path("content");
            if (!blocks.isArray()) {
                return ToolResult.failure("The MCP tool returned invalid content.");
            }
            var text = new ArrayList<String>();
            for (var item : blocks) {
                if ("text".equals(item.path("type").asString()) && item.path("text").isString()) {
                    text.add(item.path("text").stringValue());
                }
            }
            var structured = result.path("structuredContent");
            String content = text.isEmpty() && structured.isObject() ? structured.toString() : String.join("\n", text);
            if (result.path("isError").asBoolean(false)) {
                return ToolResult.failure(content.isBlank() ? "The MCP tool reported an error." : content);
            }
            if (text.isEmpty() && !structured.isObject() && !blocks.isEmpty()) {
                return ToolResult.failure("The MCP tool returned content without a supported text or JSON result.");
            }
            return ToolResult.success(content);
        } catch (McpClientException ex) {
            return ToolResult.failure(ex.getMessage());
        }
    }
}
