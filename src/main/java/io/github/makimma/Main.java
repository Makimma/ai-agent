package io.github.makimma;

import io.github.makimma.agent.AgentRunner;
import io.github.makimma.agent.AgentTaskService;
import io.github.makimma.agent.JsonConversationStore;
import io.github.makimma.clients.llm.EmbeddingClient;
import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.memory.JsonMemoryStore;
import io.github.makimma.memory.MemoryService;
import io.github.makimma.properties.ContextProperties;
import io.github.makimma.properties.LlmProperties;
import io.github.makimma.properties.MemoryProperties;
import io.github.makimma.properties.TelegramProperties;
import io.github.makimma.telegram.TelegramChannel;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.impl.AgentsMdLoader;
import io.github.makimma.tools.impl.EditFileTool;
import io.github.makimma.tools.impl.ListTreeTool;
import io.github.makimma.tools.impl.McpToolLoader;
import io.github.makimma.tools.impl.MemorySaveTool;
import io.github.makimma.tools.impl.MemorySearchTool;
import io.github.makimma.tools.impl.ReadFileTool;
import io.github.makimma.tools.impl.ShellCommandTool;
import io.github.makimma.tools.impl.SkillsMdLoader;
import io.micrometer.observation.ObservationRegistry;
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
import java.util.concurrent.ExecutionException;

@SpringBootApplication
@ConfigurationPropertiesScan
public class Main {
    private static final String OWNER_SESSION_ID = "owner";

    static void main(String[] args) throws IOException {
        try (var context = SpringApplication.run(Main.class, args)) {
            var environment = context.getEnvironment();
            var prompt = environment.getProperty("agent.demo-prompt");
            var client = context.getBean(LlmClient.class);
            var model = context.getBean(LlmProperties.class).getModel();
            var jsonMapper = context.getBean(JsonMapper.class);
            var observations = context.getBean(ObservationRegistry.class);
            var workspace = Path.of(".");
            var tools = new ArrayList<Tool>(List.of(
                    new ReadFileTool(workspace), new ListTreeTool(workspace), new EditFileTool(workspace)));
            context.getBeanProvider(ShellCommandTool.class).ifAvailable(tools::add);
            context.getBean(McpToolLoader.class).addTo(tools);
            var memoryProperties = context.getBean(MemoryProperties.class);
            if (memoryProperties.enabled()) {
                var store = new JsonMemoryStore(memoryProperties.directory(), jsonMapper);
                var memory = new MemoryService(store, context.getBean(EmbeddingClient.class), memoryProperties.embeddingModel());
                tools.add(new MemorySaveTool(memory, jsonMapper));
                tools.add(new MemorySearchTool(memory, jsonMapper));
            }
            int maxToolRounds = environment.getProperty("agent.max-tool-rounds", Integer.class, 8);
            var runner = new AgentRunner(client, model, jsonMapper, tools, maxToolRounds,
                    new AgentsMdLoader(workspace), new SkillsMdLoader(workspace),
                    context.getBean(ContextProperties.class), observations);
            int queueCapacity = environment.getProperty("agent.task-queue.capacity", Integer.class, 32);
            var telegramProperties = context.getBean(TelegramProperties.class);
            var sessionsDirectory = Path.of(environment.getProperty("agent.sessions.directory", "./data/sessions"));
            var sessions = prompt == null ? new JsonConversationStore(sessionsDirectory, jsonMapper) : null;
            try (var telegram = prompt == null && telegramProperties.isEnabled() ? new TelegramChannel(telegramProperties) : null;
                 var tasks = new AgentTaskService(runner, queueCapacity, sessions, observations)) {
                if (prompt == null) {
                    if (telegram != null) {
                        telegram.start(tasks, OWNER_SESSION_ID);
                    }
                    try {
                        runInteractive(tasks);
                    } finally {
                        if (telegram != null) {
                            telegram.stopReceiving();
                        }
                    }
                } else {
                    System.out.println(awaitAnswer(tasks, prompt));
                }
            }
        }
    }

    private static void runInteractive(AgentTaskService tasks) throws IOException {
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
                System.out.println(awaitAnswer(tasks, prompt));
            } catch (LlmClientException | IllegalStateException ex) {
                System.err.println("Error: " + ex.getMessage());
            }
        }
    }

    private static String awaitAnswer(AgentTaskService tasks, String prompt) throws IOException {
        try {
            return tasks.submit(OWNER_SESSION_ID, prompt).result().toCompletableFuture().get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for the agent response.", ex);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            if (ex.getCause() instanceof Error error) {
                throw error;
            }
            throw new IOException("Agent task failed.", ex.getCause());
        }
    }
}
