package io.github.makimma.cli;

import io.github.makimma.agent.AgentTaskService;
import io.github.makimma.exceptions.LlmClientException;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;

@Component
public final class CliChannel {
    private final AgentTaskService tasks;

    public CliChannel(AgentTaskService tasks) {
        this.tasks = tasks;
    }

    public void runOnce(String sessionId, String prompt) throws IOException {
        System.out.println(awaitAnswer(sessionId, prompt));
    }

    public void runInteractive(String sessionId) throws IOException {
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
                runOnce(sessionId, prompt);
            } catch (LlmClientException | IllegalStateException ex) {
                System.err.println("Error: " + ex.getMessage());
            }
        }
    }

    private String awaitAnswer(String sessionId, String prompt) throws IOException {
        try {
            return tasks.submit(sessionId, prompt).result().toCompletableFuture().get();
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
