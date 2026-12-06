package io.github.makimma.configuration;

import io.github.makimma.clients.llm.LiteLlmApi;
import io.github.makimma.clients.llm.LiteLlmEmbeddingApi;
import io.github.makimma.clients.llm.LiteLlmResponses;
import io.github.makimma.properties.LlmProperties;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

@Configuration
public class LlmConfiguration {

    @Bean
    public RestClient llmRestClient(RestClient.Builder builder, LlmProperties llmProperties,
                                    ObservationRegistry observations) {
        return builder
                .baseUrl(llmProperties.getBaseUrl())
                .defaultHeaders(httpHeaders -> httpHeaders.setBearerAuth(llmProperties.getApiKey()))
                .requestInterceptor(LiteLlmResponses.correlateResponses(observations))
                .build();
    }

    @Bean
    public HttpServiceProxyFactory liteLlmProxyFactory(RestClient llmRestClient) {
        return HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(llmRestClient))
                .build();
    }

    @Bean
    public LiteLlmApi liteLlmApi(HttpServiceProxyFactory liteLlmProxyFactory) {
        return liteLlmProxyFactory.createClient(LiteLlmApi.class);
    }

    @Bean
    public LiteLlmEmbeddingApi liteLlmEmbeddingApi(HttpServiceProxyFactory liteLlmProxyFactory) {
        return liteLlmProxyFactory.createClient(LiteLlmEmbeddingApi.class);
    }
}
