package com.ko.footballupdater.runners;

import com.ko.footballupdater.configuration.LlmClientConfig;
import com.ko.footballupdater.configuration.LlmProperties;
import com.ko.footballupdater.llm.OpenAiCompatibleLlmClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Logs the LLM configuration at startup and, for an OpenAI-compatible server, checks it is reachable and lists
 * the configured models. Runs in the background and never fails startup.
 */
@Slf4j
@Component
public class LlmHealthCheckRunner implements ApplicationRunner {

    static final Duration CHECK_TIMEOUT = Duration.ofSeconds(10);

    public record HealthResult(boolean reachable, List<String> missingModels, String error) {
    }

    @Autowired
    private LlmProperties llmProperties;

    @Autowired
    private OpenAiCompatibleLlmClient openAiCompatibleLlmClient;

    @Override
    public void run(ApplicationArguments args) {
        CompletableFuture.runAsync(this::check);
    }

    public HealthResult check() {
        String provider = llmProperties.getProvider() != null ? llmProperties.getProvider().trim().toLowerCase(Locale.ROOT) : "";
        log.atInfo().setMessage(String.format("LLM enabled=%s provider=%s model=%s visionModel=%s visionEnabled=%s timeout=%ss",
                llmProperties.isEnabled(), provider, llmProperties.getModel(), llmProperties.getVisionModel(),
                llmProperties.isVisionEnabled(), llmProperties.getTimeoutSeconds())).log();
        if (!llmProperties.isEnabled() || !LlmClientConfig.PROVIDER_OPENAI.equals(provider)) {
            return null;
        }
        try {
            List<String> available = openAiCompatibleLlmClient.listModels(CHECK_TIMEOUT);
            // The vision model only matters when vision is enabled
            List<String> configured = new ArrayList<>();
            configured.add(llmProperties.getModel());
            if (llmProperties.isVisionEnabled()) {
                configured.add(llmProperties.getVisionModel());
            }
            List<String> missing = new ArrayList<>();
            for (String model : configured) {
                if (model != null && !available.contains(model) && !missing.contains(model)) {
                    missing.add(model);
                }
            }
            if (missing.isEmpty()) {
                log.atInfo().setMessage("LLM server " + llmProperties.getBaseUrl() + " is reachable and lists the configured models").log();
            } else {
                log.atWarn().setMessage("LLM server " + llmProperties.getBaseUrl() + " is reachable but doesn't list " + missing
                        + ". Available: " + available).log();
            }
            return new HealthResult(true, missing, null);
        } catch (Exception ex) {
            log.atWarn().setMessage("LLM server " + llmProperties.getBaseUrl() + " is not reachable, LLM steps will fall back until it is: "
                    + ex.getMessage()).log();
            return new HealthResult(false, List.of(), ex.getMessage());
        }
    }
}
