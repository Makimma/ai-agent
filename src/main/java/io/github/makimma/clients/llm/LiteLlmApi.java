package io.github.makimma.clients.llm;

import io.github.makimma.dto.requests.ChatCompletionRequest;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

@HttpExchange
public interface LiteLlmApi {
    @PostExchange("/v1/chat/completions")
    ChatCompletionResponse complete(@RequestBody ChatCompletionRequest request);
}
