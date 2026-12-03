package io.github.makimma;

import io.github.makimma.agent.AgentRunner;
import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.properties.LlmProperties;
import io.github.makimma.tools.impl.EditFileTool;
import io.github.makimma.tools.impl.ListTreeTool;
import io.github.makimma.tools.impl.ReadFileTool;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

@SpringBootApplication
@ConfigurationPropertiesScan
public class Main {
    static void main(String[] args) throws IOException {
        try (var context = SpringApplication.run(Main.class, args)) {
            var environment = context.getEnvironment();
            var prompt = environment.getProperty("agent.demo-prompt");
            if (prompt == null || prompt.isBlank()) {
                throw new IllegalArgumentException("Set a non-blank --agent.demo-prompt before running the agent.");
            }
            var client = context.getBean(LlmClient.class);
            var model = context.getBean(LlmProperties.class).getModel();
            var jsonMapper = context.getBean(JsonMapper.class);
            var workspace = Path.of(".");
            var tools = List.of(new ReadFileTool(workspace), new ListTreeTool(workspace), new EditFileTool(workspace));
            int maxToolRounds = environment.getProperty("agent.max-tool-rounds", Integer.class, 8);
            var runner = new AgentRunner(client, model, jsonMapper, tools, maxToolRounds);
            System.out.println(runner.run(prompt));
        }
    }
}
