package io.github.makimma.clients.llm;

import io.github.makimma.dto.requests.EmbeddingRequest;
import io.github.makimma.dto.responses.EmbeddingResponse;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

@HttpExchange
public interface LiteLlmEmbeddingApi {
    @PostExchange("/v1/embeddings")
    EmbeddingResponse embed(@RequestBody EmbeddingRequest request);
}
