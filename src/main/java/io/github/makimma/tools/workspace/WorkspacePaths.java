package io.github.makimma.tools.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;

final class WorkspacePaths {
    private final Path root;

    WorkspacePaths(Path root) throws IOException {
        this.root = root.toRealPath();
        if (!Files.isDirectory(this.root)) {
            throw new NotDirectoryException(this.root.toString());
        }
    }

    Path resolveExisting(String value) throws IOException {
        Path relativePath = root.getFileSystem().getPath(value);
        if (relativePath.getRoot() != null) {
            throw new IllegalArgumentException("The 'path' argument must be relative to the workspace.");
        }

        Path path = root.resolve(relativePath).normalize();
        checkInsideWorkspace(path);
        Path realPath = path.toRealPath();
        checkInsideWorkspace(realPath);
        return realPath;
    }

    Path relativePath(Path path) {
        return root.relativize(path);
    }

    Path root() {
        return root;
    }

    private void checkInsideWorkspace(Path path) {
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("The requested path is outside the workspace.");
        }
    }
}
