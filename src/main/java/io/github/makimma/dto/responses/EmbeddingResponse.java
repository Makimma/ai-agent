package io.github.makimma.dto.responses;

import java.util.List;

public record EmbeddingResponse(String model, List<Item> data, TokenUsage usage) {
    public record Item(double[] embedding) {
    }
}
