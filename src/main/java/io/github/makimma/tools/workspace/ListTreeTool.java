package io.github.makimma.tools.workspace;

import io.github.makimma.tools.Tool;
import io.github.makimma.tools.ToolDefinition;
import io.github.makimma.tools.ToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;

public class ListTreeTool implements Tool {
    private static final int DEFAULT_DEPTH = 3;
    private static final int MAX_DEPTH = 8;
    private static final int DEFAULT_ENTRIES = 200;
    private static final int MAX_ENTRIES = 500;

    private final WorkspacePaths workspace;

    public ListTreeTool(Path workspace) throws IOException {
        this.workspace = new WorkspacePaths(workspace);
    }

    @Override
    public ToolDefinition getDefinition() {
        var parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        var properties = parameters.putObject("properties");
        properties.putObject("path")
                .put("type", "string")
                .put("description", "Directory path relative to the workspace")
                .put("default", ".");
        properties.putObject("max_depth")
                .put("type", "integer")
                .put("description", "Number of levels below the starting directory")
                .put("minimum", 1)
                .put("maximum", MAX_DEPTH)
                .put("default", DEFAULT_DEPTH);
        properties.putObject("max_entries")
                .put("type", "integer")
                .put("description", "Maximum number of files and directories below the starting directory")
                .put("minimum", 1)
                .put("maximum", MAX_ENTRIES)
                .put("default", DEFAULT_ENTRIES);

        return new ToolDefinition(
                "list_tree",
                "List a workspace directory as an indented tree without following links during traversal.",
                parameters
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments) {
        if (arguments == null || !arguments.isObject()) {
            return ToolResult.failure("Tool arguments must be a JSON object.");
        }
        var path = arguments.get("path");
        if (path != null && (!path.isString() || path.stringValue().isBlank())) {
            return ToolResult.failure("The 'path' argument must be a non-blank string.");
        }

        try {
            int depth = readLimit(arguments, "max_depth", DEFAULT_DEPTH, MAX_DEPTH);
            int entries = readLimit(arguments, "max_entries", DEFAULT_ENTRIES, MAX_ENTRIES);
            Path directory = workspace.resolveExisting(path == null ? "." : path.stringValue());
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                return ToolResult.failure("The requested path must point to a directory.");
            }

            String label = workspace.relativePath(directory).toString();
            var display = new StringBuilder(escapeLineBreaks(label.isEmpty() ? "." : label)).append("/\n");
            Files.walkFileTree(directory, Set.of(), depth, new TreeVisitor(directory, entries, display));
            return ToolResult.success(display.toString());
        } catch (InvalidPathException ex) {
            return ToolResult.failure("The 'path' argument is not a valid directory path.");
        } catch (IllegalArgumentException ex) {
            return ToolResult.failure(ex.getMessage());
        } catch (NoSuchFileException ex) {
            return ToolResult.failure("The requested directory was not found.");
        } catch (AccessDeniedException ex) {
            return ToolResult.failure("Access to the requested directory was denied.");
        } catch (IOException ex) {
            return ToolResult.failure("Could not list the requested directory.");
        }
    }

    private static int readLimit(JsonNode arguments, String name, int defaultValue, int maximum) {
        var value = arguments.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt()
                || value.intValue() < 1 || value.intValue() > maximum) {
            throw new IllegalArgumentException("The '" + name + "' argument must be an integer from 1 to " + maximum + ".");
        }
        return value.intValue();
    }

    private static String escapeLineBreaks(String name) {
        return name.replace("\r", "\\r").replace("\n", "\\n");
    }

    private static final class TreeVisitor extends SimpleFileVisitor<Path> {
        private final Path start;
        private final StringBuilder display;
        private int remainingEntries;

        private TreeVisitor(Path start, int maxEntries, StringBuilder display) {
            this.start = start;
            this.remainingEntries = maxEntries;
            this.display = display;
        }

        @Override
        public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
            if (directory.equals(start)) {
                return FileVisitResult.CONTINUE;
            }
            if (!directory.toRealPath().equals(directory)) {
                return appendEntry(directory, " [link]", FileVisitResult.SKIP_SUBTREE);
            }
            return appendEntry(directory, "/", FileVisitResult.CONTINUE);
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            String suffix = "";
            if (attributes.isSymbolicLink()) {
                suffix = " [link]";
            } else if (attributes.isDirectory()) {
                suffix = "/";
            }
            return appendEntry(file, suffix, FileVisitResult.CONTINUE);
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException exception) throws IOException {
            if (file.equals(start)) {
                throw exception;
            }
            return appendEntry(file, " [unavailable]", FileVisitResult.CONTINUE);
        }

        private FileVisitResult appendEntry(Path path, String suffix, FileVisitResult next) {
            if (remainingEntries == 0) {
                display.append("... (entry limit reached)\n");
                return FileVisitResult.TERMINATE;
            }
            int depth = start.relativize(path).getNameCount();
            display.append("  ".repeat(depth))
                    .append(escapeLineBreaks(path.getFileName().toString()))
                    .append(suffix)
                    .append('\n');
            remainingEntries--;
            return next;
        }
    }
}
