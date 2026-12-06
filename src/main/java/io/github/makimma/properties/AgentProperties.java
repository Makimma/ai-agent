package io.github.makimma.properties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.nio.file.Path;

@Validated
@ConfigurationProperties("agent")
public record AgentProperties(
        String demoPrompt,
        @DefaultValue("8") @Positive int maxToolRounds,
        @DefaultValue @Valid TaskQueue taskQueue,
        @DefaultValue Sessions sessions
) {
    public record TaskQueue(@DefaultValue("32") @Positive int capacity) {
    }

    public record Sessions(@DefaultValue("./data/sessions") Path directory) {
    }
}
