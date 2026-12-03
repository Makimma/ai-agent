package io.github.makimma.agent;

import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.dto.ToolCall;
import io.github.makimma.dto.requests.ChatCompletionRequest;
import io.github.makimma.dto.requests.ChatCompletionRequest.FunctionTool;
import io.github.makimma.dto.requests.ChatCompletionRequest.Message;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.ToolResult;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class AgentRunner {
    private final LlmClient client;
    private final String model;
    private final ObjectReader argumentsReader;
    private final Map<String, Tool> toolsByName;
    private final List<FunctionTool> definitions;
    private final int maxToolRounds;

    public AgentRunner(LlmClient client, String model, JsonMapper jsonMapper, List<Tool> tools, int maxToolRounds) {
        if (maxToolRounds < 1) {
            throw new IllegalArgumentException("The maximum number of tool rounds must be at least one.");
        }

        this.client = client;
        this.model = model;
        this.argumentsReader = jsonMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.maxToolRounds = maxToolRounds;

        var registry = new HashMap<String, Tool>();
        var toolDefinitions = new ArrayList<FunctionTool>();
        for (var tool : tools) {
            var definition = tool.getDefinition();
            if (registry.putIfAbsent(definition.name(), tool) != null) {
                throw new IllegalArgumentException("Duplicate tool name: " + definition.name());
            }
            toolDefinitions.add(new FunctionTool("function", definition));
        }
        this.toolsByName = Map.copyOf(registry);
        this.definitions = List.copyOf(toolDefinitions);
    }

    public String run(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("The user prompt must not be blank.");
        }

        var messages = new ArrayList<Message>();
        var callIds = new HashSet<String>();
        messages.add(new Message("user", prompt));

        for (int completedRounds = 0; ; completedRounds++) {
            var request = new ChatCompletionRequest(model, List.copyOf(messages),
                    definitions.isEmpty() ? null : definitions);
            var choice = client.complete(request).choices().getFirst();
            if (choice == null || choice.message() == null) {
                throw new LlmClientException("LiteLLM returned no assistant message.");
            }

            var assistant = choice.message();
            var calls = assistant.toolCalls();
            if (calls == null || calls.isEmpty()) {
                if (assistant.content() == null || assistant.content().isBlank()) {
                    throw new LlmClientException("LiteLLM returned neither a text answer nor tool calls.");
                }
                return assistant.content();
            }

            if (completedRounds == maxToolRounds) {
                throw new IllegalStateException("Tool round limit reached (" + maxToolRounds + ").");
            }

            validateCallIds(calls, callIds);
            messages.add(new Message("assistant", assistant.content(), List.copyOf(calls), null));
            for (var call : calls) {
                var result = executeTool(call);
                String content = result.success() ? result.content() : "Error: " + result.content();
                messages.add(new Message("tool", content, null, call.id()));
            }
        }
    }

    private static void validateCallIds(List<ToolCall> calls, Set<String> callIds) {
        for (var call : calls) {
            if (call == null || call.id() == null || call.id().isBlank()) {
                throw new LlmClientException("LiteLLM returned a tool call without an ID.");
            }
            if (!callIds.add(call.id())) {
                throw new LlmClientException("LiteLLM repeated a tool call ID.");
            }
        }
    }

    private ToolResult executeTool(ToolCall call) {
        var function = call.function();
        if (!"function".equals(call.type()) || function == null || function.name() == null) {
            return ToolResult.failure("Unsupported tool call.");
        }
        var tool = toolsByName.get(function.name());
        if (tool == null) {
            return ToolResult.failure("Unsupported tool call.");
        }
        if (function.arguments() == null || function.arguments().isBlank()) {
            return ToolResult.failure("Tool arguments must be a valid JSON object.");
        }

        JsonNode arguments;
        try {
            arguments = argumentsReader.readTree(function.arguments());
        } catch (JacksonException ex) {
            return ToolResult.failure("Tool arguments must be a valid JSON object.");
        }
        if (arguments == null || !arguments.isObject()) {
            return ToolResult.failure("Tool arguments must be a valid JSON object.");
        }
        return tool.execute(arguments);
    }
}
