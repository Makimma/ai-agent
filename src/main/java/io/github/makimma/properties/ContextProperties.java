package io.github.makimma.properties;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Getter
@Setter
@Validated
@ConfigurationProperties("agent.context")
public class ContextProperties {
    private String compactionModel;

    @Positive
    private int windowTokens = 131_072;
    @Positive
    private int maxCompletionTokens = 4096;
    @Positive
    private int summaryTokens = 1024;
    @PositiveOrZero
    private int safetyMarginTokens = 512;
    @PositiveOrZero
    private int recentTurns = 2;

    @AssertTrue(message = "The context window must leave room for input after reserving output and a safety margin.")
    public boolean isInputBudgetAvailable() {
        return (long) windowTokens > (long) safetyMarginTokens + Math.max(maxCompletionTokens, summaryTokens);
    }
}
