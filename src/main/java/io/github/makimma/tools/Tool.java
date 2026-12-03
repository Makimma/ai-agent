package io.github.makimma.tools;

import tools.jackson.databind.JsonNode;

public interface Tool {
    ToolDefinition getDefinition();
    ToolResult execute(JsonNode arguments);
}
