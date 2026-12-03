package io.github.makimma.tools.impl;

import io.github.makimma.tools.Tool;
import io.github.makimma.tools.ToolDefinition;
import io.github.makimma.tools.ToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

public class ReadFileTool implements Tool {
    private static final int MAX_FILE_BYTES = 64 * 1024;

    private final Path workspace;

    public ReadFileTool(Path workspace) throws IOException {
        this.workspace = workspace.toRealPath();
        if (!Files.isDirectory(this.workspace)) {
            throw new NotDirectoryException(this.workspace.toString());
        }
    }

    @Override
    public ToolDefinition getDefinition() {
        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        ObjectNode path = parameters
                .putObject("properties")
                .putObject("path");
        path.put("type", "string");
        path.put("description", "Path to the file relative to the workspace directory");
        parameters.putArray("required").add("path");

        return new ToolDefinition(
                "read_file",
                "Read the contents of a UTF-8 text file in the workspace (up to 64 KiB).",
                parameters
        );
    }

    @Override
    public ToolResult execute(JsonNode arguments) {
        JsonNode pathArgument = arguments == null ? null : arguments.get("path");
        if (pathArgument == null || !pathArgument.isString() || pathArgument.stringValue().isBlank()) {
            return ToolResult.failure("The 'path' argument must be a non-blank string.");
        }

        try {
            Path relativePath = workspace.getFileSystem().getPath(pathArgument.stringValue());
            if (relativePath.getRoot() != null) {
                return ToolResult.failure("The 'path' argument must be relative to the workspace.");
            }

            Path path = workspace.resolve(relativePath).normalize();
            if (!path.startsWith(workspace)) {
                return ToolResult.failure("The requested path is outside the workspace.");
            }

            Path realPath = path.toRealPath();
            if (!realPath.startsWith(workspace)) {
                return ToolResult.failure("The requested path is outside the workspace.");
            }

            BasicFileAttributes attributes = Files.readAttributes(
                    realPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isRegularFile()) {
                return ToolResult.failure("The requested path must point to a regular file.");
            }

            try (InputStream input = Files.newInputStream(realPath, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
                if (bytes.length > MAX_FILE_BYTES) {
                    return ToolResult.failure("The file exceeds the 64 KiB read limit.");
                }

                String content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                return ToolResult.success(content);
            }
        } catch (InvalidPathException ex) {
            return ToolResult.failure("The 'path' argument is not a valid file path.");
        } catch (NoSuchFileException ex) {
            return ToolResult.failure("The requested file was not found.");
        } catch (AccessDeniedException ex) {
            return ToolResult.failure("Access to the requested file was denied.");
        } catch (CharacterCodingException ex) {
            return ToolResult.failure("The requested file is not valid UTF-8 text.");
        } catch (IOException ex) {
            return ToolResult.failure("Could not read the requested file.");
        }
    }
}
