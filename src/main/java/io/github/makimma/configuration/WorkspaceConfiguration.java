package io.github.makimma.configuration;

import io.github.makimma.tools.impl.AgentsMdLoader;
import io.github.makimma.tools.impl.EditFileTool;
import io.github.makimma.tools.impl.ListTreeTool;
import io.github.makimma.tools.impl.ReadFileTool;
import io.github.makimma.tools.impl.SkillsMdLoader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Path;

@Configuration(proxyBeanMethods = false)
public class WorkspaceConfiguration {
    private final Path workspace = Path.of(".");

    @Bean
    ReadFileTool readFileTool() throws IOException {
        return new ReadFileTool(workspace);
    }

    @Bean
    ListTreeTool listTreeTool() throws IOException {
        return new ListTreeTool(workspace);
    }

    @Bean
    EditFileTool editFileTool() throws IOException {
        return new EditFileTool(workspace);
    }

    @Bean
    AgentsMdLoader agentsMdLoader() throws IOException {
        return new AgentsMdLoader(workspace);
    }

    @Bean
    SkillsMdLoader skillsMdLoader() throws IOException {
        return new SkillsMdLoader(workspace);
    }
}
