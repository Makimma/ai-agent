package io.github.makimma.agent;

import io.github.makimma.dto.requests.ChatCompletionRequest.Message;
import io.github.makimma.tools.impl.AgentsMdLoader.Instruction;
import io.github.makimma.tools.impl.SkillsMdLoader.Skill;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

final class SystemMessageBuilder {
    private final ObjectWriter skillCatalogWriter;

    SystemMessageBuilder(JsonMapper jsonMapper) {
        this.skillCatalogWriter = jsonMapper.writer();
    }

    String skillCatalog(List<Skill> skills) {
        if (skills.isEmpty()) {
            return "";
        }
        return """
                Available project skills
                Select a skill when its description fits the task or the user asks for it by name.
                Use read_file with the listed path to load its SKILL.md before using the skill.
                Resolve any referenced resources relative to that skill's directory and read them as needed.
                """ + skillCatalogWriter.writeValueAsString(skills);
    }

    List<Message> prependTo(List<Message> history, List<Instruction> instructions, String skillCatalog) {
        if (instructions.isEmpty() && skillCatalog.isEmpty()) {
            return List.copyOf(history);
        }

        var content = new StringBuilder();
        if (!instructions.isEmpty()) {
            content.append("""
                    Apply each AGENTS.md instruction only within its listed directory and descendants.
                    If applicable instructions conflict, follow the one closest to the target.
                    Explicit user instructions take precedence over workspace instructions.
                    """);
            for (var instruction : instructions) {
                var directory = instruction.directory().toString();
                content.append("\nInstructions from ").append(instruction.source())
                        .append(" for directory ").append(directory.isEmpty() ? "." : directory)
                        .append("\n").append(instruction.content()).append("\n");
            }
        }
        if (!skillCatalog.isEmpty()) {
            content.append('\n').append(skillCatalog);
        }

        var messages = new ArrayList<Message>(history.size() + 1);
        messages.add(new Message("system", content.toString()));
        messages.addAll(history);
        return List.copyOf(messages);
    }
}
