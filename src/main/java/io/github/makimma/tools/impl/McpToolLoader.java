package io.github.makimma.tools.impl;

import io.github.makimma.clients.mcp.McpApi;
import io.github.makimma.clients.mcp.McpClient;
import io.github.makimma.exceptions.McpClientException;
import io.github.makimma.properties.McpProperties;
import io.github.makimma.tools.Tool;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;

@Component
public final class McpToolLoader {
    private final McpProperties properties;
    private final JsonMapper jsonMapper;
    private final McpApi api;

    public McpToolLoader(McpProperties properties, JsonMapper jsonMapper, McpApi api) {
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.api = api;
    }

    public void addTo(List<Tool> tools) {
        var names = new HashSet<String>();
        tools.forEach(tool -> names.add(tool.getDefinition().name()));
        var servers = new TreeMap<>(properties.servers());
        for (var entry : servers.entrySet()) {
            var serverId = entry.getKey();
            try {
                var client = new McpClient(entry.getValue().url(), jsonMapper, api);
                for (var remoteTool : client.listTools()) {
                    var tool = new McpTool(serverId, client, remoteTool);
                    var name = tool.getDefinition().name();
                    if (names.add(name)) {
                        tools.add(tool);
                    } else {
                        System.err.println("Skipping duplicate MCP tool " + name + ".");
                    }
                }
            } catch (McpClientException | IllegalArgumentException ex) {
                System.err.println("Could not load tools from MCP server " + serverId + ". " + ex.getMessage());
            }
        }
    }
}
