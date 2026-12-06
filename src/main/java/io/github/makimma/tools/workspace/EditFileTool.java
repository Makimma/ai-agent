package io.github.makimma.tools.workspace;

import io.github.makimma.tools.Tool;
import io.github.makimma.tools.ToolDefinition;
import io.github.makimma.tools.ToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

public class EditFileTool implements Tool {
    private final WorkspacePaths workspace;

    public EditFileTool(Path workspace) throws IOException {
        this.workspace = new WorkspacePaths(workspace);
    }

    @Override
    public ToolDefinition getDefinition() {
        var parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        var properties = parameters.putObject("properties");
        properties.putObject("path")
                .put("type", "string")
                .put("description", "Path to an existing file relative to the workspace")
                .put("minLength", 1);
        properties.putObject("old_text")
                .put("type", "string")
                .put("description", "Exact text to replace, including whitespace and line endings. Must occur once.")
                .put("minLength", 1);
        properties.putObject("new_text")
                .put("type", "string")
                .put("description", "Replacement text. Pass an empty string to remove the match.");
        parameters.putArray("required").add("path").add("old_text").add("new_text");

        return new ToolDefinition(
                "edit_file",
                "Replace one exact match in an existing UTF-8 workspace file. The file size limit is 64 KiB.",
                parameters
        );
    }

    @Override
    public synchronized ToolResult execute(JsonNode arguments) {
        if (arguments == null || !arguments.isObject()) {
            return ToolResult.failure("Tool arguments must be a JSON object.");
        }
        var path = arguments.path("path");
        var oldText = arguments.path("old_text");
        var newText = arguments.path("new_text");
        if (!path.isString() || path.stringValue().isBlank()) {
            return ToolResult.failure("The 'path' argument must be a non-blank string.");
        }
        if (!oldText.isString() || oldText.stringValue().isEmpty()) {
            return ToolResult.failure("The 'old_text' argument must be a non-empty string.");
        }
        if (!newText.isString()) {
            return ToolResult.failure("The 'new_text' argument must be a string.");
        }

        try {
            Path file = workspace.resolveExisting(path.stringValue());
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                return ToolResult.failure("The requested path must point to a regular file.");
            }
            return replaceMatch(file, oldText.stringValue(), newText.stringValue());
        } catch (InvalidPathException ex) {
            return ToolResult.failure("The 'path' argument is not a valid file path.");
        } catch (IllegalArgumentException ex) {
            return ToolResult.failure(ex.getMessage());
        } catch (NoSuchFileException ex) {
            return ToolResult.failure("The requested file was not found.");
        } catch (AccessDeniedException ex) {
            return ToolResult.failure("Access to the requested file was denied.");
        } catch (WorkspaceTextFiles.SizeLimitExceededException ex) {
            return ToolResult.failure("The file exceeds the 64 KiB edit limit.");
        } catch (CharacterCodingException ex) {
            return ToolResult.failure("The file and replacement must be valid UTF-8 text.");
        } catch (AtomicMoveNotSupportedException ex) {
            return ToolResult.failure("The file system does not support atomic file replacement.");
        } catch (IOException ex) {
            return ToolResult.failure("Could not edit the requested file.");
        }
    }

    private static ToolResult replaceMatch(Path file, String oldText, String newText) throws IOException {
        String original = WorkspaceTextFiles.read(file);
        int match = original.indexOf(oldText);
        if (match < 0) {
            return ToolResult.failure("The 'old_text' argument was not found in the file.");
        }
        if (original.indexOf(oldText, match + 1) >= 0) {
            return ToolResult.failure("The 'old_text' argument matches more than once. Include more surrounding text.");
        }
        if (oldText.equals(newText)) {
            return ToolResult.success("The replacement is identical to the existing text.");
        }
        if ((long) original.length() - oldText.length() + newText.length() > WorkspaceTextFiles.MAX_FILE_BYTES) {
            return ToolResult.failure("The edited file would exceed the 64 KiB edit limit.");
        }

        String updated = original.substring(0, match) + newText + original.substring(match + oldText.length());
        var encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(updated));
        if (encoded.remaining() > WorkspaceTextFiles.MAX_FILE_BYTES) {
            return ToolResult.failure("The edited file would exceed the 64 KiB edit limit.");
        }
        byte[] replacement = new byte[encoded.remaining()];
        encoded.get(replacement);
        return replaceFile(file, original, replacement);
    }

    private static ToolResult replaceFile(Path file, String original, byte[] replacement) throws IOException {
        if (!Files.isWritable(file)) {
            return ToolResult.failure("Access to the requested file was denied.");
        }

        Path temporary = Files.createTempFile(file.getParent(), ".edit-file-", ".tmp");
        boolean replaced = false;
        try {
            Files.copy(file, temporary, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES,
                    LinkOption.NOFOLLOW_LINKS);
            Files.write(temporary, replacement, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS);
            if (!original.equals(WorkspaceTextFiles.read(file))) {
                return ToolResult.failure("The file changed during editing. Read it again before retrying.");
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            replaced = true;
            return ToolResult.success("Replaced one occurrence in the file.");
        } finally {
            if (!replaced) {
                Files.deleteIfExists(temporary);
            }
        }
    }
}
