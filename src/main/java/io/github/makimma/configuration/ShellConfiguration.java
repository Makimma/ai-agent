package io.github.makimma.configuration;

import io.github.makimma.properties.ShellProperties;
import io.github.makimma.shell.DockerShellRunner;
import io.github.makimma.tools.shell.ShellCommandTool;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(prefix = "agent.shell", name = "enabled", havingValue = "true")
public class ShellConfiguration {
    @Bean
    public ShellCommandTool shellCommandTool(ShellProperties properties) {
        return new ShellCommandTool(properties, new DockerShellRunner(properties));
    }
}
