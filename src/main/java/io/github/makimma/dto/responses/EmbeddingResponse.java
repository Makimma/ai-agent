package io.github.makimma.dto.responses;

import java.util.List;

public record EmbeddingResponse(String model, List<Item> data) {
    public record Item(double[] embedding) {
    }
}
