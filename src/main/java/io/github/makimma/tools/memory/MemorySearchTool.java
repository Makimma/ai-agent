package io.github.makimma.tools.memory;

import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.memory.MemoryService;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.ToolDefinition;
import io.github.makimma.tools.ToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;
import java.util.Map;

public final class MemorySearchTool implements Tool {
    private static final int DEFAULT_LIMIT = 3;
    private static final int MAX_LIMIT = 10;

    private final MemoryService memory;
    private final JsonMapper jsonMapper;

    public MemorySearchTool(MemoryService memory, JsonMapper jsonMapper) {
        this.memory = memory;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public ToolDefinition getDefinition() {
        var parameters = JsonNodeFactory.instance.objectNode().put("type", "object");
        var properties = parameters.putObject("properties");
        properties.putObject("query")
                .put("type", "string").put("minLength", 1).put("maxLength", MemoryService.MAX_TEXT_LENGTH)
                .put("description", "The fact, preference, or topic to recall.");
        properties.putObject("limit").put("type", "integer")
                .put("default", DEFAULT_LIMIT).put("minimum", 1).put("maximum", MAX_LIMIT);
        parameters.putArray("required").add("query");
        return new ToolDefinition("memory_search",
                "Find saved facts and preferences by meaning. Use it when the user asks about something they may have saved.",
                parameters);
    }

    @Override
    public ToolResult execute(JsonNode arguments) {
        var queryValue = arguments == null ? null : arguments.get("query");
        if (queryValue == null || !queryValue.isString()) {
            return ToolResult.failure("The 'query' argument must be a non-blank string.");
        }
        String query = queryValue.stringValue().strip();
        if (query.isEmpty() || query.length() > MemoryService.MAX_TEXT_LENGTH) {
            return ToolResult.failure("The 'query' argument must contain between 1 and " +
                    MemoryService.MAX_TEXT_LENGTH + " characters.");
        }

        int limit = DEFAULT_LIMIT;
        var limitValue = arguments.get("limit");
        if (limitValue != null) {
            if (!limitValue.isIntegralNumber() || !limitValue.canConvertToInt() ||
                    limitValue.intValue() < 1 || limitValue.intValue() > MAX_LIMIT) {
                return ToolResult.failure("The 'limit' argument must be an integer between 1 and " + MAX_LIMIT + ".");
            }
            limit = limitValue.intValue();
        }
        try {
            return ToolResult.success(jsonMapper.writeValueAsString(Map.of("matches", memory.search(query, limit))));
        } catch (IOException | LlmClientException ex) {
            return ToolResult.failure(ex.getMessage());
        }
    }
}
