package io.github.makimma.memory;

import io.github.makimma.storage.AtomicFiles;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class JsonMemoryStore {
    static final int SCHEMA_VERSION = 1;

    private final Path path;
    private final JsonMapper jsonMapper;
    private final ObjectReader snapshotReader;

    public JsonMemoryStore(Path directory, JsonMapper jsonMapper) {
        this.path = directory.toAbsolutePath().normalize().resolve("owner.json");
        this.jsonMapper = jsonMapper;
        this.snapshotReader = jsonMapper.readerFor(Snapshot.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    Optional<Snapshot> load() throws IOException {
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            Snapshot snapshot = snapshotReader.readValue(input);
            if (snapshot == null) {
                throw new IllegalArgumentException("Missing memory snapshot.");
            }
            return Optional.of(snapshot);
        } catch (NoSuchFileException ex) {
            return Optional.empty();
        } catch (IOException | JacksonException | IllegalArgumentException ex) {
            throw new IOException("Could not read the memory store.", ex);
        }
    }

    void save(Snapshot snapshot) throws IOException {
        try {
            AtomicFiles.write(path, jsonMapper.writeValueAsBytes(snapshot));
        } catch (IOException | JacksonException ex) {
            throw new IOException("Could not write the memory store.", ex);
        }
    }

    record Snapshot(int schemaVersion, String embeddingModel, String responseModel, List<Entry> entries) {
        Snapshot {
            if (schemaVersion != SCHEMA_VERSION || embeddingModel == null || embeddingModel.isBlank() ||
                    responseModel == null || responseModel.isBlank() || entries == null || entries.isEmpty()) {
                throw new IllegalArgumentException("Invalid or unsupported memory snapshot.");
            }
            entries = List.copyOf(entries);
            int dimension = entries.getFirst().embedding().length;
            if (entries.stream().anyMatch(entry -> entry.embedding().length != dimension)) {
                throw new IllegalArgumentException("Memory snapshot contains vectors with different dimensions.");
            }
        }
    }

    record Entry(UUID id, String text, Instant createdAt, double[] embedding) {
        Entry {
            if (id == null || text == null || text.isBlank() || createdAt == null || embedding == null ||
                    Arrays.stream(embedding).noneMatch(value -> value != 0) ||
                    Arrays.stream(embedding).anyMatch(value -> !Double.isFinite(value))) {
                throw new IllegalArgumentException("Invalid memory entry.");
            }
        }
    }
}
