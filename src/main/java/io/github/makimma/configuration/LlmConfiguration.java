package io.github.makimma.configuration;

import io.github.makimma.clients.llm.LiteLlmApi;
import io.github.makimma.properties.LlmProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

@Configuration
public class LlmConfiguration {

    @Bean
    public RestClient llmRestClient(LlmProperties llmProperties) {
        return RestClient.builder()
                .baseUrl(llmProperties.getBaseUrl())
                .defaultHeaders(httpHeaders -> httpHeaders.setBearerAuth(llmProperties.getMasterKey()))
                .build();
    }

    @Bean
    public LiteLlmApi liteLlmApi(RestClient liteLlmRestClient) {
        return HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(liteLlmRestClient))
                .build()
                .createClient(LiteLlmApi.class);
    }
}
