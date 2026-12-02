package com.ko.footballupdater.configuration;

import com.ko.footballupdater.llm.AnthropicLlmClient;
import com.ko.footballupdater.llm.LlmClient;
import com.ko.footballupdater.llm.OpenAiCompatibleLlmClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.util.Locale;

/**
 * Picks the LlmClient used by the agents from llm.provider (LLM_PROVIDER).
 */
@Slf4j
@Configuration
public class LlmClientConfig {

    public static final String PROVIDER_ANTHROPIC = "anthropic";
    public static final String PROVIDER_OPENAI = "openai";

    @Bean
    @Primary
    public LlmClient llmClient(LlmProperties llmProperties, AnthropicLlmClient anthropicLlmClient, OpenAiCompatibleLlmClient openAiCompatibleLlmClient) {
        return selectClient(llmProperties, anthropicLlmClient, openAiCompatibleLlmClient);
    }

    public static LlmClient selectClient(LlmProperties llmProperties, LlmClient anthropicLlmClient, LlmClient openAiCompatibleLlmClient) {
        String provider = llmProperties.getProvider() == null || llmProperties.getProvider().isBlank()
                ? PROVIDER_ANTHROPIC : llmProperties.getProvider().trim().toLowerCase(Locale.ROOT);
        return switch (provider) {
            case PROVIDER_ANTHROPIC -> anthropicLlmClient;
            case PROVIDER_OPENAI -> {
                if (llmProperties.isEnabled() && (llmProperties.getBaseUrl() == null || llmProperties.getBaseUrl().isBlank())) {
                    throw new IllegalStateException("LLM_PROVIDER=openai needs LLM_BASE_URL, e.g. http://mac-studio.local:8000/v1");
                }
                yield openAiCompatibleLlmClient;
            }
            default -> throw new IllegalStateException("Unknown LLM_PROVIDER '" + llmProperties.getProvider() + "', use anthropic or openai");
        };
    }
}
