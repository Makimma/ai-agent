package io.github.makimma.agent;

import io.github.makimma.agent.ConversationSession.Snapshot;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class JsonConversationStore {
    private final Path directory;
    private final JsonMapper jsonMapper;
    private final ObjectReader snapshotReader;

    public JsonConversationStore(Path directory, JsonMapper jsonMapper) {
        this.directory = directory.toAbsolutePath().normalize();
        this.jsonMapper = jsonMapper;
        this.snapshotReader = jsonMapper.readerFor(Snapshot.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    ConversationSession load(String sessionId) {
        Path path = snapshotPath(sessionId);
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            Snapshot snapshot = snapshotReader.readValue(input);
            if (snapshot == null) {
                throw new IllegalArgumentException("Missing conversation snapshot.");
            }
            return ConversationSession.restore(snapshot);
        } catch (NoSuchFileException ex) {
            return new ConversationSession();
        } catch (IOException | JacksonException | IllegalArgumentException ex) {
            throw new IllegalStateException("Could not load conversation history from " + path + ".", ex);
        }
    }

    void save(String sessionId, ConversationSession session) {
        Path path = snapshotPath(sessionId);
        try {
            byte[] data = jsonMapper.writeValueAsBytes(session.snapshot());
            Files.createDirectories(directory);
            Path temporary = Files.createTempFile(directory, ".session-", ".tmp");
            try {
                Files.write(temporary, data, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.SYNC);
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | RuntimeException ex) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException cleanupFailure) {
                    ex.addSuppressed(cleanupFailure);
                }
                throw ex;
            }
            session.markSaved();
        } catch (IOException | JacksonException ex) {
            throw new IllegalStateException("Could not save conversation history to " + path + ".", ex);
        }
    }

    private Path snapshotPath(String sessionId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(sessionId.getBytes(StandardCharsets.UTF_8));
            return directory.resolve(HexFormat.of().formatHex(digest) + ".json");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable.", ex);
        }
    }
}
