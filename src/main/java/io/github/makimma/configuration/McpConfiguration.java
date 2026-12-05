package io.github.makimma.configuration;

import io.github.makimma.clients.mcp.McpApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

@Configuration
public class McpConfiguration {
    @Bean
    public McpApi mcpApi() {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(3_000);
        requestFactory.setReadTimeout(10_000);
        var restClient = RestClient.builder()
                .requestFactory(requestFactory)
                // Preserve the response body so the reader can extract JSON-RPC errors.
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
        return HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(restClient))
                .build()
                .createClient(McpApi.class);
    }
}
