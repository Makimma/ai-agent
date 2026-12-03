package io.github.makimma;

import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.dto.ToolCall;
import io.github.makimma.dto.requests.ChatCompletionRequest;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.properties.LlmProperties;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.ToolResult;
import io.github.makimma.tools.impl.EditFileTool;
import io.github.makimma.tools.impl.ListTreeTool;
import io.github.makimma.tools.impl.ReadFileTool;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@SpringBootApplication
@ConfigurationPropertiesScan
public class Main {
    static void main(String[] args) throws IOException {
        try (var context = SpringApplication.run(Main.class, args)) {
            var client = context.getBean(LlmClient.class);
            var model = context.getBean(LlmProperties.class).getModel();
            var jsonMapper = context.getBean(JsonMapper.class);
            var workspace = Path.of(".");
            var tools = Stream.of(new ReadFileTool(workspace), new ListTreeTool(workspace), new EditFileTool(workspace))
                    .collect(Collectors.toUnmodifiableMap(tool -> tool.getDefinition().name(), Function.identity()));
            var definitions = tools.values().stream()
                    .map(tool -> new ChatCompletionRequest.FunctionTool("function", tool.getDefinition()))
                    .toList();
            var prompt = context.getEnvironment().getProperty(
                    "agent.demo-prompt", ""
            );

            var messages = new ArrayList<ChatCompletionRequest.Message>();
            messages.add(new ChatCompletionRequest.Message("user", prompt));
            var request = new ChatCompletionRequest(model, messages, definitions);
            var assistant = client.complete(request).choices().getFirst().message();
            var toolCalls = assistant.toolCalls();
            if (toolCalls == null || toolCalls.isEmpty()) {
                System.out.println(assistant.content());
                return;
            }

            messages.add(new ChatCompletionRequest.Message("assistant", assistant.content(), toolCalls, null));
            for (var call : toolCalls) {
                if (call.id() == null || call.id().isBlank()) {
                    throw new LlmClientException("LiteLLM returned a tool call without an ID");
                }
                var result = executeTool(call, tools, jsonMapper);
                String content = result.success() ? result.content() : "Error: " + result.content();
                messages.add(new ChatCompletionRequest.Message("tool", content, null, call.id()));
            }

            var answer = client.complete(new ChatCompletionRequest(model, messages, definitions))
                    .choices().getFirst().message();
            if (answer.toolCalls() != null && !answer.toolCalls().isEmpty()) {
                return;
            }
            if (answer.content() == null) {
                throw new LlmClientException("LiteLLM did not return a text answer after the tool results");
            }
            System.out.println(answer.content());
        }
    }

    private static ToolResult executeTool(ToolCall call, Map<String, Tool> tools, JsonMapper jsonMapper) {
        var function = call.function();
        if (!"function".equals(call.type()) || function == null || function.name() == null) {
            return ToolResult.failure("Unsupported tool call.");
        }
        var tool = tools.get(function.name());
        if (tool == null) {
            return ToolResult.failure("Unsupported tool call.");
        }
        if (function.arguments() == null || function.arguments().isBlank()) {
            return ToolResult.failure("Tool arguments must contain valid JSON.");
        }

        try {
            return tool.execute(jsonMapper.readTree(function.arguments()));
        } catch (JacksonException ex) {
            return ToolResult.failure("Tool arguments must contain valid JSON.");
        }
    }
}
