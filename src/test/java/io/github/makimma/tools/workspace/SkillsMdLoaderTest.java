package io.github.makimma.tools.workspace;

import io.github.makimma.tools.workspace.SkillsMdLoader.Skill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SkillsMdLoaderTest {
    @TempDir
    Path workspace;

    @Test
    void readsUnicodeAndYamlBlockScalarsFromUtf8WithCrLfAndBom() throws IOException {
        writeSkill("обзор-кода", "\uFEFF" + """
                ---
                name: обзор-кода
                description: >-
                  Проверяет Java-код: находит ошибки
                  и помогает с тестами.
                metadata:
                  version: "1"
                ---
                Порядок проведения проверки.
                """.replace("\n", "\r\n"));

        assertThat(new SkillsMdLoader(workspace).discover()).containsExactly(
                new Skill("обзор-кода", "Проверяет Java-код: находит ошибки и помогает с тестами.",
                        ".agents/skills/обзор-кода/SKILL.md"));
    }

    @Test
    void skipsInvalidFrontMatterAndLeavesValidSkillsAvailable() throws IOException {
        writeSkill("mismatch", "---\nname: different\ndescription: Mismatched folder.\n---\n");
        writeSkill("missing-description", "---\nname: missing-description\n---\n");
        writeSkill("bad--name", "---\nname: bad--name\ndescription: Invalid name.\n---\n");
        writeSkill("duplicate", "---\nname: duplicate\ndescription: One\ndescription: Two\n---\n");
        writeSkill("good", "---\nname: good\ndescription: A valid skill.\n---\n");

        assertThat(new SkillsMdLoader(workspace).discover()).containsExactly(
                new Skill("good", "A valid skill.", ".agents/skills/good/SKILL.md"));
    }

    private void writeSkill(String directory, String content) throws IOException {
        var dir = Files.createDirectories(workspace.resolve(".agents/skills").resolve(directory));
        Files.writeString(dir.resolve("SKILL.md"), content);
    }
}
