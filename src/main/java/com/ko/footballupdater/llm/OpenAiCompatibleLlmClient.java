package com.ko.footballupdater.llm;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ko.footballupdater.configuration.LlmProperties;
import io.netty.channel.ChannelOption;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * LlmClient for any OpenAI-compatible chat completions server, such as a local oMLX server.
 * <p>
 * Structured output is requested with response_format json_schema, generated from the target class the
 * same way the Anthropic client does. If the server rejects that, it falls back to json_object with the
 * schema in the system prompt, then to the prompt alone, and remembers which mode works. Reasoning
 * blocks (&lt;think&gt;...&lt;/think&gt;) and Markdown code fences are stripped before parsing. Anything that
 * can't be parsed or is missing required fields throws LlmException, so callers' fallbacks apply.
 */
@Slf4j
@Component
public class OpenAiCompatibleLlmClient implements LlmClient {

    enum ResponseFormatMode {
        JSON_SCHEMA,
        JSON_OBJECT,
        PROMPT_ONLY
    }

    private static final Pattern THINK_BLOCK = Pattern.compile("(?is)<think>.*?</think>");
    private static final Pattern UNCLOSED_THINK = Pattern.compile("(?is)^.*</think>");
    private static final Pattern CODE_FENCE = Pattern.compile("(?s)^\\s*```[a-zA-Z]*\\s*(.*?)\\s*```\\s*$");
    private static final int MAX_LOGGED_BODY = 500;

    private final ObjectMapper objectMapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Autowired
    private LlmProperties llmProperties;

    private volatile WebClient webClient;

    // Response format that last worked, per model
    private final Map<String, ResponseFormatMode> modeByModel = new ConcurrentHashMap<>();

    public OpenAiCompatibleLlmClient() {
    }

    // For tests
    public OpenAiCompatibleLlmClient(LlmProperties llmProperties) {
        this.llmProperties = llmProperties;
    }

    @Override
    public boolean isEnabled() {
        return llmProperties.isEnabled();
    }

    WebClient webClient() {
        if (webClient == null) {
            synchronized (this) {
                if (webClient == null) {
                    HttpClient httpClient = HttpClient.create()
                            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10_000)
                            .responseTimeout(Duration.ofSeconds(llmProperties.getTimeoutSeconds()));
                    WebClient.Builder builder = WebClient.builder()
                            .clientConnector(new ReactorClientHttpConnector(httpClient))
                            .baseUrl(baseUrl())
                            // Images are sent inline as base64
                            .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(32 * 1024 * 1024));
                    if (llmProperties.getOpenaiApiKey() != null && !llmProperties.getOpenaiApiKey().isBlank()) {
                        builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + llmProperties.getOpenaiApiKey());
                    }
                    webClient = builder.build();
                }
            }
        }
        return webClient;
    }

    private String baseUrl() {
        String baseUrl = llmProperties.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("LLM_BASE_URL must be set when llm.provider=openai");
        }
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    @Override
    public <T> T generateStructured(String systemPrompt, String userPrompt, Class<T> responseType) throws LlmException {
        return generateStructured(llmProperties.getModel(), systemPrompt, userPrompt, List.of(), responseType);
    }

    @Override
    public <T> T generateStructured(String model, String systemPrompt, String userPrompt, List<LlmImage> images, Class<T> responseType) throws LlmException {
        if (!isEnabled()) {
            throw new LlmException("LLM is disabled");
        }
        ObjectNode schema;
        try {
            schema = JsonSchemas.schemaFor(responseType);
        } catch (RuntimeException ex) {
            throw new LlmException("Unable to build JSON schema for " + responseType.getSimpleName(), ex);
        }

        ResponseFormatMode mode = modeByModel.getOrDefault(model, ResponseFormatMode.JSON_SCHEMA);
        while (true) {
            ObjectNode request = buildRequest(model, systemPrompt, userPrompt, images, responseType, schema, mode);
            String responseBody;
            long start = System.nanoTime();
            try {
                responseBody = webClient().post()
                        .uri("/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue(request.toString())
                        .retrieve()
                        .bodyToMono(String.class)
                        .block(Duration.ofSeconds(llmProperties.getTimeoutSeconds() + 5));
            } catch (WebClientResponseException ex) {
                ResponseFormatMode next = nextMode(mode);
                if (ex.getStatusCode().is4xxClientError() && next != null) {
                    log.atInfo().setMessage("LLM server rejected response_format " + mode + " (" + ex.getStatusCode().value()
                            + "), retrying with " + next).addKeyValue("model", model).log();
                    mode = next;
                    continue;
                }
                throw new LlmException("LLM request failed with status " + ex.getStatusCode().value() + ": "
                        + truncate(ex.getResponseBodyAsString()), ex);
            } catch (IllegalStateException ex) {
                // block() timing out, or LLM_BASE_URL missing
                throw new LlmException("LLM request failed: " + ex.getMessage(), ex);
            } catch (RuntimeException ex) {
                throw new LlmException("LLM request failed: " + ex.getMessage(), ex);
            }

            modeByModel.put(model, mode);
            logUsage(model, mode, responseType, images.size(), responseBody, (System.nanoTime() - start) / 1_000_000);
            return parseResponse(responseBody, responseType, schema);
        }
    }

    private void logUsage(String model, ResponseFormatMode mode, Class<?> responseType, int imageCount, String responseBody, long millis) {
        long promptTokens = -1;
        long completionTokens = -1;
        try {
            JsonNode usage = objectMapper.readTree(responseBody).path("usage");
            promptTokens = usage.path("prompt_tokens").asLong(-1);
            completionTokens = usage.path("completion_tokens").asLong(-1);
        } catch (Exception ignored) {
            // usage is optional
        }
        log.atInfo().setMessage("LLM request completed")
                .addKeyValue("model", model)
                .addKeyValue("responseType", responseType.getSimpleName())
                .addKeyValue("responseFormat", mode)
                .addKeyValue("images", imageCount)
                .addKeyValue("millis", millis)
                .addKeyValue("promptTokens", promptTokens)
                .addKeyValue("completionTokens", completionTokens)
                .log();
    }

    private static ResponseFormatMode nextMode(ResponseFormatMode mode) {
        return switch (mode) {
            case JSON_SCHEMA -> ResponseFormatMode.JSON_OBJECT;
            case JSON_OBJECT -> ResponseFormatMode.PROMPT_ONLY;
            case PROMPT_ONLY -> null;
        };
    }

    ObjectNode buildRequest(String model, String systemPrompt, String userPrompt, List<LlmImage> images,
                            Class<?> responseType, ObjectNode schema, ResponseFormatMode mode) {
        ObjectNode request = objectMapper.createObjectNode();
        request.put("model", model);
        request.put("max_tokens", llmProperties.getMaxTokens());
        request.put("stream", false);

        String system = systemPrompt;
        if (mode != ResponseFormatMode.JSON_SCHEMA) {
            // The server won't enforce the schema, so describe it in the prompt
            system = systemPrompt + "\n\nRespond with only a JSON object that matches this JSON schema, with no other text:\n" + schema.toString();
        }

        ArrayNode messages = request.putArray("messages");
        ObjectNode systemMessage = messages.addObject();
        systemMessage.put("role", "system");
        systemMessage.put("content", system);

        ObjectNode userMessage = messages.addObject();
        userMessage.put("role", "user");
        if (images.isEmpty()) {
            userMessage.put("content", userPrompt);
        } else {
            ArrayNode content = userMessage.putArray("content");
            for (LlmImage image : images) {
                ObjectNode imagePart = content.addObject();
                imagePart.put("type", "image_url");
                imagePart.putObject("image_url").put("url",
                        "data:" + image.mediaType() + ";base64," + Base64.getEncoder().encodeToString(image.data()));
            }
            ObjectNode textPart = content.addObject();
            textPart.put("type", "text");
            textPart.put("text", userPrompt);
        }

        if (mode == ResponseFormatMode.JSON_SCHEMA) {
            ObjectNode responseFormat = request.putObject("response_format");
            responseFormat.put("type", "json_schema");
            ObjectNode jsonSchema = responseFormat.putObject("json_schema");
            jsonSchema.put("name", responseType.getSimpleName());
            jsonSchema.set("schema", schema);
            jsonSchema.put("strict", true);
        } else if (mode == ResponseFormatMode.JSON_OBJECT) {
            request.putObject("response_format").put("type", "json_object");
        }
        return request;
    }

    <T> T parseResponse(String responseBody, Class<T> responseType, ObjectNode schema) throws LlmException {
        JsonNode root;
        try {
            root = objectMapper.readTree(responseBody);
        } catch (Exception ex) {
            throw new LlmException("LLM server returned invalid JSON: " + truncate(responseBody), ex);
        }
        JsonNode choice = root.path("choices").path(0);
        if (choice.isMissingNode()) {
            throw new LlmException("LLM response has no choices: " + truncate(responseBody));
        }
        String finishReason = choice.path("finish_reason").asText("");
        if ("length".equals(finishReason)) {
            throw new LlmException("LLM response was truncated (max_tokens)");
        }
        String content = contentText(choice.path("message").path("content"));
        if (content == null || content.isBlank()) {
            throw new LlmException("LLM response has no text content");
        }

        String json = extractJson(content);
        JsonNode value;
        try {
            value = objectMapper.readTree(json);
        } catch (Exception ex) {
            throw new LlmException("LLM output is not valid JSON: " + truncate(content), ex);
        }
        List<String> missing = missingRequiredFields(value, schema);
        if (!missing.isEmpty()) {
            throw new LlmException("LLM output is missing required fields " + missing);
        }
        try {
            return objectMapper.treeToValue(value, responseType);
        } catch (Exception ex) {
            throw new LlmException("LLM output doesn't match " + responseType.getSimpleName() + ": " + ex.getMessage(), ex);
        }
    }

    private static String contentText(JsonNode content) {
        if (content.isTextual()) {
            return content.asText();
        }
        if (content.isArray()) {
            StringBuilder text = new StringBuilder();
            for (JsonNode part : content) {
                if ("text".equals(part.path("type").asText()) && part.path("text").isTextual()) {
                    text.append(part.path("text").asText());
                }
            }
            return text.toString();
        }
        return null;
    }

    /**
     * Remove reasoning blocks and Markdown fences, then take the outermost JSON object.
     */
    static String extractJson(String content) {
        String text = THINK_BLOCK.matcher(content).replaceAll("");
        if (text.toLowerCase(Locale.ROOT).contains("</think>")) {
            // Some servers drop the opening tag
            text = UNCLOSED_THINK.matcher(text).replaceFirst("");
        }
        text = text.trim();
        var fence = CODE_FENCE.matcher(text);
        if (fence.matches()) {
            text = fence.group(1).trim();
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1);
        }
        return text;
    }

    /**
     * Required top-level properties that are absent or null. Nested values are checked by the callers' validators.
     */
    static List<String> missingRequiredFields(JsonNode value, ObjectNode schema) {
        if (!value.isObject()) {
            return List.of("(response is not a JSON object)");
        }
        java.util.ArrayList<String> missing = new java.util.ArrayList<>();
        Iterator<JsonNode> required = schema.path("required").elements();
        while (required.hasNext()) {
            String name = required.next().asText();
            JsonNode field = value.get(name);
            if (field == null || field.isNull()) {
                missing.add(name);
            }
        }
        return missing;
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= MAX_LOGGED_BODY ? value : value.substring(0, MAX_LOGGED_BODY) + "...";
    }

    /**
     * List the server's model ids (GET {base}/models), used by the startup health check.
     */
    public List<String> listModels(Duration timeout) throws LlmException {
        try {
            String body = webClient().get().uri("/models").retrieve().bodyToMono(String.class).block(timeout);
            JsonNode data = objectMapper.readTree(body).path("data");
            java.util.ArrayList<String> ids = new java.util.ArrayList<>();
            for (JsonNode model : data) {
                if (model.path("id").isTextual()) {
                    ids.add(model.path("id").asText());
                }
            }
            return ids;
        } catch (Exception ex) {
            throw new LlmException("Unable to list models: " + ex.getMessage(), ex);
        }
    }
}
