package io.github.makimma.configuration;

import io.github.makimma.agent.AgentRunner;
import io.github.makimma.agent.AgentTaskService;
import io.github.makimma.agent.JsonConversationStore;
import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.properties.AgentProperties;
import io.github.makimma.properties.ContextProperties;
import io.github.makimma.properties.LlmProperties;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.mcp.McpToolLoader;
import io.github.makimma.tools.workspace.AgentsMdLoader;
import io.github.makimma.tools.workspace.SkillsMdLoader;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

@Configuration(proxyBeanMethods = false)
public class AgentConfiguration {
    @Bean
    AgentRunner agentRunner(LlmClient client, LlmProperties llm, AgentProperties agent, ContextProperties context,
                            JsonMapper jsonMapper, ObservationRegistry observations, List<Tool> localTools,
                            McpToolLoader mcp, AgentsMdLoader agents, SkillsMdLoader skills) {
        var tools = new ArrayList<>(localTools);
        mcp.addTo(tools);
        return new AgentRunner(client, llm.getModel(), jsonMapper, tools, agent.maxToolRounds(), agents, skills,
                context, observations);
    }

    @Bean
    JsonConversationStore conversationStore(AgentProperties properties, JsonMapper jsonMapper) {
        return new JsonConversationStore(properties.sessions().directory(), jsonMapper);
    }

    @Bean
    AgentTaskService agentTaskService(AgentRunner runner, AgentProperties properties,
                                      JsonConversationStore store, ObservationRegistry observations) {
        var sessionStore = properties.demoPrompt() == null ? store : null;
        return new AgentTaskService(runner, properties.taskQueue().capacity(), sessionStore, observations);
    }
}
