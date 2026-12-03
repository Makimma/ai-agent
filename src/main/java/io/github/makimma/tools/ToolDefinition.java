package io.github.makimma.tools;

import tools.jackson.databind.JsonNode;

public record ToolDefinition(
        String name,
        String description,
        JsonNode parameters) {
}
