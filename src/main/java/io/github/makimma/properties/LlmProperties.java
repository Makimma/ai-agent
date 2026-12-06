package io.github.makimma.properties;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "llm")
public class LlmProperties {

    @NotBlank
    private String baseUrl;

    @NotBlank
    private String model;

    @NotBlank(message = "Set LITELLM_API_KEY to a LiteLLM virtual key.")
    private String apiKey;
}
