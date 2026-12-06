package io.github.makimma;

import io.github.makimma.agent.AgentRunner;
import io.github.makimma.agent.ConversationSession;
import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.properties.ContextProperties;
import io.github.makimma.properties.LlmProperties;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.impl.AgentsMdLoader;
import io.github.makimma.tools.impl.EditFileTool;
import io.github.makimma.tools.impl.ListTreeTool;
import io.github.makimma.tools.impl.McpToolLoader;
import io.github.makimma.tools.impl.ReadFileTool;
import io.github.makimma.tools.impl.ShellCommandTool;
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
import java.util.List;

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
            context.getBeanProvider(ShellCommandTool.class).ifAvailable(tools::add);
            context.getBean(McpToolLoader.class).addTo(tools);
            int maxToolRounds = environment.getProperty("agent.max-tool-rounds", Integer.class, 8);
            var runner = new AgentRunner(client, model, jsonMapper, tools, maxToolRounds,
                    new AgentsMdLoader(workspace), new SkillsMdLoader(workspace), context.getBean(ContextProperties.class));
            if (prompt == null) {
                runInteractive(runner);
            } else {
                System.out.println(runner.run(prompt));
            }
        }
    }

    private static void runInteractive(AgentRunner runner) throws IOException {
        var console = System.console();
        var input = console != null && console.isTerminal()
                ? new BufferedReader(console.reader())
                : new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        var session = new ConversationSession();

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
                System.out.println(runner.run(prompt, session));
            } catch (LlmClientException | IllegalStateException ex) {
                System.err.println("Error: " + ex.getMessage());
            }
        }
    }
}
