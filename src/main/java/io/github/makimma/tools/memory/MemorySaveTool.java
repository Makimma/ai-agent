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

public final class MemorySaveTool implements Tool {
    private final MemoryService memory;
    private final JsonMapper jsonMapper;

    public MemorySaveTool(MemoryService memory, JsonMapper jsonMapper) {
        this.memory = memory;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public ToolDefinition getDefinition() {
        var parameters = JsonNodeFactory.instance.objectNode().put("type", "object");
        parameters.putObject("properties").putObject("text")
                .put("type", "string").put("minLength", 1).put("maxLength", MemoryService.MAX_TEXT_LENGTH)
                .put("description", "A standalone fact or preference to remember.");
        parameters.putArray("required").add("text");
        return new ToolDefinition("memory_save",
                "Save a fact or preference for future conversations. Use only when the user explicitly asks to remember it.",
                parameters);
    }

    @Override
    public ToolResult execute(JsonNode arguments) {
        var value = arguments == null ? null : arguments.get("text");
        if (value == null || !value.isString()) {
            return ToolResult.failure("The 'text' argument must be a non-blank string.");
        }
        String text = value.stringValue().strip();
        if (text.isEmpty() || text.length() > MemoryService.MAX_TEXT_LENGTH) {
            return ToolResult.failure("The 'text' argument must contain between 1 and " +
                    MemoryService.MAX_TEXT_LENGTH + " characters.");
        }
        try {
            return ToolResult.success(jsonMapper.writeValueAsString(memory.save(text)));
        } catch (IOException | LlmClientException ex) {
            return ToolResult.failure(ex.getMessage());
        }
    }
}
