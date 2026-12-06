package io.github.makimma.agent;

import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.dto.ToolCall;
import io.github.makimma.dto.requests.ChatCompletionRequest.FunctionTool;
import io.github.makimma.dto.requests.ChatCompletionRequest.Message;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.observability.AgentObservations;
import io.github.makimma.properties.ContextProperties;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.ToolResult;
import io.github.makimma.tools.mcp.McpTool;
import io.github.makimma.tools.workspace.AgentsMdLoader;
import io.github.makimma.tools.workspace.AgentsMdLoader.Instruction;
import io.github.makimma.tools.workspace.SkillsMdLoader;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class AgentRunner {
    private final LlmClient client;
    private final ObjectReader argumentsReader;
    private final SystemMessageBuilder systemMessages;
    private final ContextWindow contextWindow;
    private final Map<String, Tool> toolsByName;
    private final List<FunctionTool> definitions;
    private final int maxToolRounds;
    private final AgentsMdLoader agentsMdLoader;
    private final SkillsMdLoader skillsMdLoader;
    private final ObservationRegistry observations;

    public AgentRunner(LlmClient client, String model, JsonMapper jsonMapper, List<Tool> tools, int maxToolRounds,
                       AgentsMdLoader agentsMdLoader, SkillsMdLoader skillsMdLoader) {
        this(client, model, jsonMapper, tools, maxToolRounds, agentsMdLoader, skillsMdLoader, new ContextProperties());
    }

    public AgentRunner(LlmClient client, String model, JsonMapper jsonMapper, List<Tool> tools, int maxToolRounds,
                       AgentsMdLoader agentsMdLoader, SkillsMdLoader skillsMdLoader, ContextProperties contextProperties) {
        this(client, model, jsonMapper, tools, maxToolRounds, agentsMdLoader, skillsMdLoader, contextProperties,
                ObservationRegistry.NOOP);
    }

    public AgentRunner(LlmClient client, String model, JsonMapper jsonMapper, List<Tool> tools, int maxToolRounds,
                       AgentsMdLoader agentsMdLoader, SkillsMdLoader skillsMdLoader, ContextProperties contextProperties,
                       ObservationRegistry observations) {
        if (maxToolRounds < 1) {
            throw new IllegalArgumentException("The maximum number of tool rounds must be at least one.");
        }

        this.client = client;
        this.argumentsReader = jsonMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.systemMessages = new SystemMessageBuilder(jsonMapper);
        this.contextWindow = new ContextWindow(client, model, jsonMapper, contextProperties);
        this.maxToolRounds = maxToolRounds;
        this.agentsMdLoader = agentsMdLoader;
        this.skillsMdLoader = skillsMdLoader;
        this.observations = observations;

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
        return run(prompt, new ConversationSession());
    }

    public String run(String prompt, ConversationSession session) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("The user prompt must not be blank.");
        }

        var turn = new ArrayList<Message>();
        turn.add(new Message("user", prompt));
        try {
            String answer = completeTurn(session, turn);
            turn.add(new Message("assistant", answer));
            session.recordTurn(turn);
            return answer;
        } catch (LlmClientException | IllegalStateException ex) {
            if (turn.size() > 1) {
                turn.add(new Message("assistant",
                        "The turn was interrupted after tool execution. The tool results above were already returned."));
                session.recordTurn(turn);
            }
            throw ex;
        }
    }

    private String completeTurn(ConversationSession session, List<Message> turn) {
        var callIds = new HashSet<String>();
        var rootInstruction = agentsMdLoader.loadRoot();
        var activeInstructions = rootInstruction.stream().toList();
        var skillCatalog = systemMessages.skillCatalog(skillsMdLoader.discover());

        for (int completedRounds = 0; ; completedRounds++) {
            var instructions = systemMessages.build(activeInstructions, skillCatalog);
            var request = contextWindow.prepare(session, turn, instructions, definitions);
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
            var roundMessages = new ArrayList<Message>(calls.size() + 1);
            roundMessages.add(new Message("assistant", assistant.content(), List.copyOf(calls), null));
            var nextInstructions = new LinkedHashMap<Path, Instruction>();
            rootInstruction.ifPresent(instruction -> nextInstructions.put(instruction.source(), instruction));
            for (var call : calls) {
                var result = observeTool(call, activeInstructions, nextInstructions);
                String content = result.success() ? result.content() : "Error: " + result.content();
                roundMessages.add(new Message("tool", content, null, call.id()));
            }
            turn.addAll(roundMessages);
            activeInstructions = List.copyOf(nextInstructions.values());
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

    private ToolResult observeTool(ToolCall call, List<Instruction> activeInstructions,
                                   Map<Path, Instruction> nextInstructions) {
        var function = call.function();
        String name = function == null ? null : function.name();
        Tool tool = name == null ? null : toolsByName.get(name);
        var observation = Observation.createNotStarted("agent.tool", observations)
                .lowCardinalityKeyValue("tool.name", tool == null ? "unknown" : name)
                .lowCardinalityKeyValue("tool.kind", tool instanceof McpTool ? "mcp" : "local");
        if (call.id().matches("[A-Za-z0-9_-]{1,128}")) {
            observation.highCardinalityKeyValue("tool.call_id", call.id());
        }
        return AgentObservations.record(observation, () -> {
            var result = executeTool(call, activeInstructions, nextInstructions);
            if (result.success()) {
                observation.lowCardinalityKeyValue("outcome", "success");
            } else {
                AgentObservations.fail(observation, "tool_failure");
            }
            return result;
        });
    }

    private ToolResult executeTool(ToolCall call, List<Instruction> activeInstructions,
                                   Map<Path, Instruction> nextInstructions) {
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
        return switch (function.name()) {
            case "read_file", "edit_file", "list_tree" ->
                    executeFileTool(tool, function.name(), arguments, activeInstructions, nextInstructions);
            default -> tool.execute(arguments);
        };
    }

    private ToolResult executeFileTool(Tool tool, String name, JsonNode arguments,
                                       List<Instruction> activeInstructions, Map<Path, Instruction> nextInstructions) {
        var pathArgument = arguments.get("path");
        boolean listing = "list_tree".equals(name);
        String path;
        if (listing && pathArgument == null) {
            path = ".";
        } else if (pathArgument != null && pathArgument.isString() && !pathArgument.stringValue().isBlank()) {
            path = pathArgument.stringValue();
        } else {
            return tool.execute(arguments);
        }

        String targetType = listing ? "directory" : "file";
        List<Instruction> scopedInstructions;
        try {
            scopedInstructions = agentsMdLoader.loadNested(path);
        } catch (InvalidPathException ex) {
            return ToolResult.failure("The 'path' argument is not a valid " + targetType + " path.");
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ToolResult.failure(ex.getMessage());
        } catch (NoSuchFileException ex) {
            return ToolResult.failure("The requested " + targetType + " was not found.");
        } catch (AccessDeniedException ex) {
            return ToolResult.failure("Access to the requested " + targetType + " was denied.");
        } catch (IOException ex) {
            return ToolResult.failure("Could not resolve the requested " + targetType + ".");
        }

        for (var instruction : scopedInstructions) {
            nextInstructions.put(instruction.source(), instruction);
        }
        if ("edit_file".equals(name) && !activeInstructions.containsAll(scopedInstructions)) {
            return ToolResult.failure("Edit deferred. Review the AGENTS.md instructions for this path and retry if appropriate.");
        }
        return tool.execute(arguments);
    }
}
