package io.github.makimma.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.util.Map;

@ConfigurationProperties("mcp")
public record McpProperties(Map<String, Server> servers) {
    public McpProperties {
        servers = servers == null ? Map.of() : Map.copyOf(servers);
    }

    public record Server(URI url) {
    }
}
