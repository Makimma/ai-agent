package io.github.makimma.properties;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.nio.file.Path;

@Validated
@ConfigurationProperties("agent.shell")
public record ShellProperties(
        boolean enabled,
        String image,
        Path workspace,
        @DefaultValue("10") @Min(1) int defaultTimeoutSeconds,
        @DefaultValue("30") @Min(1) @Max(120) int maxTimeoutSeconds,
        @DefaultValue("16384") @Min(1) @Max(65536) int maxOutputBytes
) {
    @AssertTrue(message = "The default shell timeout must not exceed the maximum shell timeout.")
    public boolean isTimeoutRangeValid() {
        return defaultTimeoutSeconds <= maxTimeoutSeconds;
    }

    @AssertTrue(message = "Set agent.shell.image and agent.shell.workspace to enable the shell tool.")
    public boolean isSandboxConfigured() {
        return !enabled || image != null && !image.isBlank() && workspace != null;
    }
}
