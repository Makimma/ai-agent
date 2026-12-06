package io.github.makimma.properties;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.nio.file.Path;

@Validated
@ConfigurationProperties("agent.memory")
public record MemoryProperties(
        boolean enabled,
        @DefaultValue("./data/memory") Path directory,
        @DefaultValue("memory-embedding") @NotBlank String embeddingModel
) {
}
