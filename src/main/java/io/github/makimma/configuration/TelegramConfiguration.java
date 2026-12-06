package io.github.makimma.configuration;

import io.github.makimma.properties.TelegramProperties;
import io.github.makimma.telegram.TelegramChannel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "agent.telegram", name = "enabled", havingValue = "true")
public class TelegramConfiguration {
    @Bean
    TelegramChannel telegramChannel(TelegramProperties properties) {
        return new TelegramChannel(properties);
    }
}
