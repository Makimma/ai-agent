package io.github.makimma.configuration;

import io.github.makimma.clients.llm.EmbeddingClient;
import io.github.makimma.memory.JsonMemoryStore;
import io.github.makimma.memory.MemoryService;
import io.github.makimma.properties.MemoryProperties;
import io.github.makimma.tools.memory.MemorySaveTool;
import io.github.makimma.tools.memory.MemorySearchTool;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "agent.memory", name = "enabled", havingValue = "true")
public class MemoryConfiguration {
    @Bean
    JsonMemoryStore memoryStore(MemoryProperties properties, JsonMapper jsonMapper) {
        return new JsonMemoryStore(properties.directory(), jsonMapper);
    }

    @Bean
    MemoryService memoryService(JsonMemoryStore store, EmbeddingClient client, MemoryProperties properties) {
        return new MemoryService(store, client, properties.embeddingModel());
    }

    @Bean
    MemorySaveTool memorySaveTool(MemoryService memory, JsonMapper jsonMapper) {
        return new MemorySaveTool(memory, jsonMapper);
    }

    @Bean
    MemorySearchTool memorySearchTool(MemoryService memory, JsonMapper jsonMapper) {
        return new MemorySearchTool(memory, jsonMapper);
    }
}
