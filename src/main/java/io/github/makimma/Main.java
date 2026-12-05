package io.github.makimma;

import io.github.makimma.agent.AgentRunner;
import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.clients.mcp.McpApi;
import io.github.makimma.clients.mcp.McpClient;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.exceptions.McpClientException;
import io.github.makimma.properties.LlmProperties;
import io.github.makimma.properties.McpProperties;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.impl.AgentsMdLoader;
import io.github.makimma.tools.impl.EditFileTool;
import io.github.makimma.tools.impl.ListTreeTool;
import io.github.makimma.tools.impl.McpTool;
import io.github.makimma.tools.impl.ReadFileTool;
import io.github.makimma.tools.impl.SkillsMdLoader;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;

@SpringBootApplication
@ConfigurationPropertiesScan
public class Main {
    static void main(String[] args) throws IOException {
        try (var context = SpringApplication.run(Main.class, args)) {
            var environment = context.getEnvironment();
            var prompt = environment.getProperty("agent.demo-prompt");
            var client = context.getBean(LlmClient.class);
            var model = context.getBean(LlmProperties.class).getModel();
            var jsonMapper = context.getBean(JsonMapper.class);
            var workspace = Path.of(".");
            var tools = new ArrayList<Tool>(List.of(
                    new ReadFileTool(workspace), new ListTreeTool(workspace), new EditFileTool(workspace)));
            addMcpTools(tools, context.getBean(McpProperties.class), jsonMapper, context.getBean(McpApi.class));
            int maxToolRounds = environment.getProperty("agent.max-tool-rounds", Integer.class, 8);
            var runner = new AgentRunner(client, model, jsonMapper, tools, maxToolRounds,
                    new AgentsMdLoader(workspace), new SkillsMdLoader(workspace));
            if (prompt == null) {
                runInteractive(runner);
            } else {
                System.out.println(runner.run(prompt));
            }
        }
    }

    private static void addMcpTools(List<Tool> tools, McpProperties properties, JsonMapper jsonMapper, McpApi api) {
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

    private static void runInteractive(AgentRunner runner) throws IOException {
        var console = System.console();
        var input = console != null && console.isTerminal()
                ? new BufferedReader(console.reader())
                : new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));

        while (true) {
            System.out.print("User> ");
            System.out.flush();
            String prompt = input.readLine();
            if (prompt == null) {
                System.out.println();
                return;
            }
            if ("/exit".equals(prompt.strip())) {
                return;
            }
            if (prompt.isBlank()) {
                continue;
            }

            try {
                System.out.println(runner.run(prompt));
            } catch (LlmClientException | IllegalStateException ex) {
                System.err.println("Error: " + ex.getMessage());
            }
        }
    }
}
