package io.github.makimma.memory;

import io.github.makimma.clients.llm.EmbeddingClient;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.memory.JsonMemoryStore.Entry;
import io.github.makimma.memory.JsonMemoryStore.Snapshot;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class MemoryService {
    public static final int MAX_TEXT_LENGTH = 2_000;

    private final JsonMemoryStore store;
    private final EmbeddingClient client;
    private final String embeddingModel;

    public MemoryService(JsonMemoryStore store, EmbeddingClient client, String embeddingModel) {
        this.store = store;
        this.client = client;
        this.embeddingModel = embeddingModel;
    }

    public synchronized SaveResult save(String text) throws IOException {
        var snapshot = load();
        var entries = snapshot.map(Snapshot::entries).orElseGet(List::of);
        for (var entry : entries) {
            if (entry.text().equals(text)) {
                return new SaveResult(entry.id(), false);
            }
        }

        var embedding = embed(text);
        if (snapshot.isPresent()) {
            verifyCompatibility(snapshot.get(), embedding);
        }
        var entry = new Entry(UUID.randomUUID(), text, Instant.now(), embedding.vector());
        var updated = new ArrayList<>(entries);
        updated.add(entry);
        store.save(new Snapshot(JsonMemoryStore.SCHEMA_VERSION, embeddingModel, embedding.responseModel(), updated));
        return new SaveResult(entry.id(), true);
    }

    public List<Match> search(String query, int limit) throws IOException {
        var snapshot = load();
        if (snapshot.isEmpty()) {
            return List.of();
        }

        var embedding = embed(query);
        verifyCompatibility(snapshot.get(), embedding);
        return snapshot.get().entries().stream()
                .map(entry -> new Match(entry.id(), entry.text(), cosine(embedding.vector(), entry.embedding())))
                .sorted(Comparator.comparingDouble(Match::score).reversed())
                .limit(limit)
                .toList();
    }

    private Optional<Snapshot> load() throws IOException {
        var snapshot = store.load();
        if (snapshot.isPresent() && !embeddingModel.equals(snapshot.get().embeddingModel())) {
            throw new IOException("The memory store uses a different embedding model. Rebuild its embeddings.");
        }
        return snapshot;
    }

    private Vector embed(String text) {
        var response = client.embed(embeddingModel, text);
        double[] input = response.data().getFirst().embedding();
        double norm = 0;
        for (double coordinate : input) {
            norm = Math.hypot(norm, coordinate);
        }
        if (!Double.isFinite(norm) || norm == 0) {
            throw new LlmClientException("LiteLLM returned an invalid embedding vector.");
        }
        var normalized = new double[input.length];
        for (int i = 0; i < input.length; i++) {
            normalized[i] = input[i] / norm;
        }
        return new Vector(response.model(), normalized);
    }

    private static void verifyCompatibility(Snapshot snapshot, Vector embedding) throws IOException {
        if (!snapshot.responseModel().equals(embedding.responseModel()) ||
                snapshot.entries().getFirst().embedding().length != embedding.vector().length) {
            throw new IOException("LiteLLM returned embeddings incompatible with the memory store. Rebuild its embeddings.");
        }
    }

    private static double cosine(double[] normalizedQuery, double[] stored) {
        double dot = 0;
        double storedNorm = 0;
        for (int i = 0; i < stored.length; i++) {
            dot += normalizedQuery[i] * stored[i];
            storedNorm = Math.hypot(storedNorm, stored[i]);
        }
        return Math.clamp(dot / storedNorm, -1.0, 1.0);
    }

    private record Vector(String responseModel, double[] vector) {
    }

    public record SaveResult(UUID id, boolean created) {
    }

    public record Match(UUID id, String text, double score) {
    }
}
