package io.github.makimma.tools.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class AgentsMdLoader {
    private static final String FILE_NAME = "AGENTS.md";

    private final WorkspacePaths workspace;

    public AgentsMdLoader(Path root) throws IOException {
        workspace = new WorkspacePaths(root);
    }

    public Optional<Instruction> loadRoot() {
        return readFrom(workspace.root());
    }

    public List<Instruction> loadNested(String path) throws IOException {
        Path target = workspace.resolveExisting(path);
        Path directory = target.equals(workspace.root()) || Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)
                ? target : target.getParent();
        var instructions = new ArrayList<Instruction>();
        while (!directory.equals(workspace.root())) {
            readFrom(directory).ifPresent(instructions::add);
            directory = directory.getParent();
        }
        return List.copyOf(instructions.reversed());
    }

    private Optional<Instruction> readFrom(Path directory) {
        Path file = directory.resolve(FILE_NAME);
        Path source = workspace.relativePath(file);
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }

        try {
            Path realPath = workspace.resolveExisting(source.toString());
            if (!Files.isRegularFile(realPath, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("The instruction path must point to a regular file.");
            }
            String content = WorkspaceTextFiles.read(realPath);
            return Optional.of(new Instruction(source, workspace.relativePath(directory), content));
        } catch (IOException | IllegalArgumentException ex) {
            throw new IllegalStateException("Could not read workspace instructions from " + source + ".", ex);
        }
    }

    public record Instruction(Path source, Path directory, String content) {
    }
}
