package io.github.makimma.tools.workspace;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

public final class SkillsMdLoader {
    private static final Logger LOGGER = LoggerFactory.getLogger(SkillsMdLoader.class);
    private static final Path SKILLS_DIRECTORY = Path.of(".agents", "skills");
    private static final String SKILL_FILE = "SKILL.md";
    private static final Pattern NAME_PATTERN = Pattern.compile("[\\p{L}\\p{N}]+(?:-[\\p{L}\\p{N}]+)*");

    private final WorkspacePaths workspace;

    public SkillsMdLoader(Path root) throws IOException {
        workspace = new WorkspacePaths(root);
    }

    public List<Skill> discover() {
        try {
            Path directory = workspace.resolveExisting(SKILLS_DIRECTORY.toString());
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            var yaml = new Yaml(new SafeConstructor(options));
            var skills = new LinkedHashMap<String, Skill>();
            try (var entries = Files.list(directory)) {
                for (var entry : entries.sorted().toList()) {
                    if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(entry)) {
                        readSkill(entry.getFileName(), yaml).ifPresent(skill -> {
                            if (skills.putIfAbsent(skill.name(), skill) != null) {
                                LOGGER.warn("Skipping duplicate skill {} at {}.", skill.name(), skill.path());
                            }
                        });
                    }
                }
            }
            return List.copyOf(skills.values());
        } catch (NoSuchFileException ex) {
            return List.of();
        } catch (IOException | UncheckedIOException | IllegalArgumentException ex) {
            LOGGER.warn("Could not discover project skills in {}.", SKILLS_DIRECTORY);
            return List.of();
        }
    }

    private Optional<Skill> readSkill(Path directoryName, Yaml yaml) {
        Path source = SKILLS_DIRECTORY.resolve(directoryName).resolve(SKILL_FILE);
        try {
            Path file = workspace.resolveExisting(source.toString());
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("SKILL.md must be a regular file.");
            }

            String content = WorkspaceTextFiles.read(file);
            if (!(yaml.load(frontMatter(content)) instanceof Map<?, ?> metadata)) {
                throw new IllegalArgumentException("YAML front matter must be a mapping.");
            }

            String name = normalize(requiredString(metadata, "name"));
            if (name.codePointCount(0, name.length()) > 64 || !NAME_PATTERN.matcher(name).matches()
                    || !name.equals(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Invalid skill name.");
            }
            if (!name.equals(normalize(directoryName.toString()))) {
                throw new IllegalArgumentException("The skill name must match its directory.");
            }

            String description = requiredString(metadata, "description");
            if (description.codePointCount(0, description.length()) > 1024) {
                throw new IllegalArgumentException("The skill description exceeds 1024 characters.");
            }

            String path = source.toString().replace(source.getFileSystem().getSeparator(), "/");
            return Optional.of(new Skill(name, description, path));
        } catch (NoSuchFileException ex) {
            return Optional.empty();
        } catch (YAMLException ex) {
            LOGGER.warn("Skipping skill at {}. Invalid YAML front matter.", source);
        } catch (IllegalArgumentException ex) {
            LOGGER.warn("Skipping skill at {}. {}", source, ex.getMessage());
        } catch (IOException ex) {
            LOGGER.warn("Skipping skill at {}. Could not read SKILL.md as UTF-8 text.", source);
        }
        return Optional.empty();
    }

    private static String frontMatter(String text) {
        String content = text.startsWith("\uFEFF") ? text.substring(1) : text;
        var lines = content.lines().iterator();
        if (!lines.hasNext() || !"---".equals(lines.next().stripTrailing())) {
            throw new IllegalArgumentException("Missing opening YAML delimiter.");
        }

        var header = new StringBuilder();
        while (lines.hasNext()) {
            String line = lines.next();
            if ("---".equals(line.stripTrailing())) {
                return header.toString();
            }
            header.append(line).append('\n');
        }
        throw new IllegalArgumentException("Missing closing YAML delimiter.");
    }

    private static String requiredString(Map<?, ?> metadata, String field) {
        if (!(metadata.get(field) instanceof String value) || value.isBlank()) {
            throw new IllegalArgumentException("The " + field + " field must be a non-blank string.");
        }
        return value.strip();
    }

    private static String normalize(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC);
    }

    public record Skill(String name, String description, String path) {
    }
}
