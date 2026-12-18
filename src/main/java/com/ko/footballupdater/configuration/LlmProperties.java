package com.ko.footballupdater.configuration;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for the LLM editor and caption agents.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "llm")
public class LlmProperties {

    /**
     * When false, the rule-based PerformanceAnalysisService and template captions are used.
     */
    private boolean enabled = false;

    /**
     * Which API the LLM client talks to: "anthropic" (default) or "openai" for any OpenAI-compatible
     * chat completions server, e.g. a local oMLX server.
     */
    private String provider = "anthropic";

    /**
     * Base URL of an OpenAI-compatible server, including the version path, e.g. http://mac-studio.local:8000/v1.
     * Only used when provider is openai.
     */
    private String baseUrl;

    /**
     * Anthropic API key. When blank the SDK's default credential lookup (ANTHROPIC_API_KEY etc.) is used.
     */
    private String apiKey;

    /**
     * Bearer token for the OpenAI-compatible server. Optional, local servers usually don't need one.
     */
    private String openaiApiKey;

    /**
     * When false, vision features (photo framing, vision QA and the identity cross-check) are skipped,
     * e.g. when the configured model can't read images.
     */
    private boolean visionEnabled = true;

    private String model = "claude-sonnet-5-5";

    /**
     * Model used for image input (photo framing and vision QA).
     */
    private String visionModel = "claude-opus-5-5";

    /**
     * Maximum number of posts sent to the editor and caption agents per run.
     */
    private int maxPostsPerRun = 10;

    private long maxTokens = 16000;

    /**
     * Request timeout in seconds.
     */
    private long timeoutSeconds = 120;

    /**
     * Waits, in seconds, before trying an OpenAI-compatible request again after a 502, 503 or 504, a connection
     * error or a timeout. One retry per entry, empty for none.
     */
    private List<Integer> transientRetryDelaysSeconds = new ArrayList<>(List.of(10, 30));

    /**
     * After a request fails every attempt with one of those errors, further requests fail straight away for this
     * many seconds instead of waiting on a server that is down. 0 turns this off.
     */
    private long unavailableCooldownSeconds = 300;

    /**
     * Location of the few-shot caption examples, editable to match the account's voice.
     */
    private String captionExamplesLocation = "classpath:llm/caption-examples.txt";
}
