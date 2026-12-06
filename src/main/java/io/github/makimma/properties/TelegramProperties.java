package io.github.makimma.properties;

import jakarta.validation.constraints.AssertTrue;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Getter
@Setter
@Validated
@ConfigurationProperties("agent.telegram")
public class TelegramProperties {
    private boolean enabled;
    private String token;
    private long ownerId;
    private String apiUrl = "https://api.telegram.org";

    @AssertTrue(message = "Set TELEGRAM_BOT_TOKEN and TELEGRAM_OWNER_ID to enable Telegram.")
    public boolean isOwnerConfigured() {
        return !enabled || token != null && !token.isBlank() && ownerId > 0;
    }
}
