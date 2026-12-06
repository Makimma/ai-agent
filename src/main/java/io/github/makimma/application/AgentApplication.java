package io.github.makimma.application;

import io.github.makimma.agent.AgentTaskService;
import io.github.makimma.cli.CliChannel;
import io.github.makimma.properties.AgentProperties;
import io.github.makimma.telegram.TelegramChannel;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Optional;

@Component
public final class AgentApplication implements ApplicationRunner {
    private static final String OWNER_SESSION_ID = "owner";

    private final AgentProperties properties;
    private final AgentTaskService tasks;
    private final CliChannel cli;
    private final Optional<TelegramChannel> telegram;

    public AgentApplication(AgentProperties properties, AgentTaskService tasks, CliChannel cli,
                            Optional<TelegramChannel> telegram) {
        this.properties = properties;
        this.tasks = tasks;
        this.cli = cli;
        this.telegram = telegram;
    }

    @Override
    public void run(ApplicationArguments arguments) throws IOException {
        String demoPrompt = properties.demoPrompt();
        if (demoPrompt != null) {
            cli.runOnce(OWNER_SESSION_ID, demoPrompt);
            return;
        }

        telegram.ifPresent(channel -> channel.start(tasks, OWNER_SESSION_ID));
        cli.runInteractive(OWNER_SESSION_ID);
    }

    @PreDestroy
    void drainAcceptedTasks() {
        try {
            telegram.ifPresent(TelegramChannel::stopReceiving);
        } finally {
            // Spring closes the Telegram sender after this bean, so accepted tasks can still reply.
            tasks.close();
        }
    }
}
