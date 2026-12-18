package com.ko.footballupdater.unit.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ko.footballupdater.configuration.LlmClientConfig;
import com.ko.footballupdater.configuration.LlmProperties;
import com.ko.footballupdater.llm.AnthropicLlmClient;
import com.ko.footballupdater.llm.LlmClient;
import com.ko.footballupdater.llm.LlmException;
import com.ko.footballupdater.llm.OpenAiCompatibleLlmClient;
import com.ko.footballupdater.llm.models.EditorResponse;
import com.ko.footballupdater.runners.LlmHealthCheckRunner;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

public class OpenAiCompatibleLlmClientTest {

    public record Sample(String name, List<Integer> values) {
    }

    record Reply(int status, String body, long delayMillis) {
        static Reply ok(String body) {
            return new Reply(200, body, 0);
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HttpServer server;
    private final List<JsonNode> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<String> authHeaders = Collections.synchronizedList(new ArrayList<>());
    private volatile Function<JsonNode, Reply> handler;
    private LlmProperties llmProperties;
    private OpenAiCompatibleLlmClient client;

    @BeforeEach
    public void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            JsonNode request = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
            requests.add(request);
            authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, handler.apply(request));
        });
        server.createContext("/v1/models", exchange -> respond(exchange,
                Reply.ok("{\"object\":\"list\",\"data\":[{\"id\":\"text-model\"},{\"id\":\"other-model\"}]}")));
        // Several threads, so a retry isn't queued behind a slow reply the client already gave up on
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
        server.start();

        llmProperties = new LlmProperties();
        llmProperties.setEnabled(true);
        llmProperties.setProvider("openai");
        llmProperties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        llmProperties.setModel("text-model");
        llmProperties.setVisionModel("vision-model");
        llmProperties.setTimeoutSeconds(5);
        // Retry brief errors without waiting, so tests stay fast
        llmProperties.setTransientRetryDelaysSeconds(new ArrayList<>(List.of(0, 0)));
        client = new OpenAiCompatibleLlmClient(llmProperties);
    }

    @AfterEach
    public void teardown() {
        server.stop(0);
    }

    private static void respond(HttpExchange exchange, Reply reply) throws IOException {
        try {
            Thread.sleep(reply.delayMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(reply.status(), bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        } catch (IOException ignored) {
            // client may have timed out
        }
    }

    private static String completion(String content) {
        try {
            return "{\"id\":\"c1\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":"
                    + MAPPER.writeValueAsString(content) + "}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}";
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    public void jsonSchema_accepted_parsesResponseAndSendsSchema() throws Exception {
        handler = request -> Reply.ok(completion("{\"name\":\"abc\",\"values\":[1,2]}"));

        Sample sample = client.generateStructured("system prompt", "user prompt", Sample.class);

        assertEquals("abc", sample.name());
        assertEquals(List.of(1, 2), sample.values());
        JsonNode request = requests.get(0);
        assertEquals("text-model", request.path("model").asText());
        assertEquals("system", request.path("messages").path(0).path("role").asText());
        assertEquals("system prompt", request.path("messages").path(0).path("content").asText());
        assertEquals("user prompt", request.path("messages").path(1).path("content").asText());
        JsonNode responseFormat = request.path("response_format");
        assertEquals("json_schema", responseFormat.path("type").asText());
        assertEquals("Sample", responseFormat.path("json_schema").path("name").asText());
        assertTrue(responseFormat.path("json_schema").path("strict").asBoolean());
        JsonNode schema = responseFormat.path("json_schema").path("schema");
        assertEquals("object", schema.path("type").asText());
        assertTrue(schema.path("properties").has("name"));
        assertTrue(schema.path("properties").has("values"));
        assertNull(authHeaders.get(0));
    }

    @Test
    public void jsonSchema_rejected_fallsBackToJsonObjectWithSchemaInPrompt_andRemembers() throws Exception {
        handler = request -> request.path("response_format").path("type").asText().equals("json_schema")
                ? new Reply(400, "{\"error\":{\"message\":\"response_format json_schema not supported\"}}", 0)
                : Reply.ok(completion("{\"name\":\"abc\",\"values\":[]}"));

        assertEquals("abc", client.generateStructured("system prompt", "user", Sample.class).name());
        assertEquals(2, requests.size());
        JsonNode fallback = requests.get(1);
        assertEquals("json_object", fallback.path("response_format").path("type").asText());
        String system = fallback.path("messages").path(0).path("content").asText();
        assertTrue(system.startsWith("system prompt"));
        assertTrue(system.contains("JSON schema"));
        assertTrue(system.contains("\"values\""));

        // The next call goes straight to json_object
        client.generateStructured("system prompt", "user", Sample.class);
        assertEquals(3, requests.size());
        assertEquals("json_object", requests.get(2).path("response_format").path("type").asText());
    }

    @Test
    public void bothResponseFormatsRejected_fallsBackToPromptOnly() throws Exception {
        handler = request -> request.has("response_format")
                ? new Reply(422, "{\"error\":\"unsupported\"}", 0)
                : Reply.ok(completion("{\"name\":\"x\",\"values\":[]}"));

        assertEquals("x", client.generateStructured("s", "u", Sample.class).name());
        assertEquals(3, requests.size());
        assertFalse(requests.get(2).has("response_format"));
    }

    @Test
    public void thinkBlocksAndCodeFences_stripped() throws Exception {
        handler = request -> Reply.ok(completion("<think>\nThe user wants {json}. Let me think...\n</think>\n\n```json\n{\"name\":\"abc\",\"values\":[3]}\n```"));

        assertEquals(List.of(3), client.generateStructured("s", "u", Sample.class).values());
    }

    @Test
    public void unclosedThinkPrefixAndSurroundingText_stripped() throws Exception {
        handler = request -> Reply.ok(completion("reasoning without an opening tag {not json}</think>Here you go: {\"name\":\"abc\",\"values\":[]} done"));

        assertEquals("abc", client.generateStructured("s", "u", Sample.class).name());
    }

    @Test
    public void imagesSentAsDataUrlPartsBeforeText_toGivenModel() throws Exception {
        handler = request -> Reply.ok(completion("{\"name\":\"abc\",\"values\":[]}"));
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3};

        client.generateStructured("vision-model", "s", "look", List.of(new LlmClient.LlmImage(jpeg, "image/jpeg")), Sample.class);

        JsonNode request = requests.get(0);
        assertEquals("vision-model", request.path("model").asText());
        JsonNode content = request.path("messages").path(1).path("content");
        assertTrue(content.isArray());
        assertEquals("image_url", content.path(0).path("type").asText());
        assertEquals("data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(jpeg),
                content.path(0).path("image_url").path("url").asText());
        assertEquals("text", content.path(1).path("type").asText());
        assertEquals("look", content.path(1).path("text").asText());
    }

    @Test
    public void slowServer_timesOutWithLlmException() {
        llmProperties.setTimeoutSeconds(1);
        llmProperties.setTransientRetryDelaysSeconds(new ArrayList<>());
        client = new OpenAiCompatibleLlmClient(llmProperties);
        handler = request -> new Reply(200, completion("{\"name\":\"late\",\"values\":[]}"), 4000);

        long start = System.currentTimeMillis();
        assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
        assertTrue(System.currentTimeMillis() - start < 3500, "should fail at the timeout, not wait for the server");
    }

    @Test
    public void invalidOrIncompleteOutput_throwsLlmException() {
        handler = request -> Reply.ok(completion("I can't produce JSON for that"));
        assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));

        handler = request -> Reply.ok(completion("{\"name\":\"only name\"}"));
        LlmException missing = assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
        assertTrue(missing.getMessage().contains("values"));

        handler = request -> Reply.ok("{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"{\\\"name\\\":\"}}]}");
        assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));

        handler = request -> new Reply(500, "{\"error\":\"boom\"}", 0);
        assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
    }

    @Test
    public void enumValueOutsideSchema_throwsLlmException() {
        handler = request -> Reply.ok(completion("{\"posts\":[{\"postId\":1,\"include\":true,\"postType\":\"MEGA_POST\",\"featuredStats\":[],\"reason\":\"x\"}],\"summaryGroups\":[]}"));

        assertThrows(LlmException.class, () -> client.generateStructured("s", "u", EditorResponse.class));
    }

    @Test
    public void apiKey_sentAsBearerToken() throws Exception {
        llmProperties.setOpenaiApiKey("local-key");
        client = new OpenAiCompatibleLlmClient(llmProperties);
        handler = request -> Reply.ok(completion("{\"name\":\"abc\",\"values\":[]}"));

        client.generateStructured("s", "u", Sample.class);

        assertEquals("Bearer local-key", authHeaders.get(0));
    }

    @Test
    public void disabled_throwsWithoutRequest() {
        llmProperties.setEnabled(false);

        assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
        assertTrue(requests.isEmpty());
    }

    @Test
    public void listModels_returnsIds() throws Exception {
        assertEquals(List.of("text-model", "other-model"), client.listModels(Duration.ofSeconds(5)));
    }

    @Test
    public void healthCheck_reportsReachableAndMissingModels() {
        LlmHealthCheckRunner runner = new LlmHealthCheckRunner();
        ReflectionTestUtils.setField(runner, "llmProperties", llmProperties);
        ReflectionTestUtils.setField(runner, "openAiCompatibleLlmClient", client);

        LlmHealthCheckRunner.HealthResult result = runner.check();
        assertTrue(result.reachable());
        assertEquals(List.of("vision-model"), result.missingModels());

        llmProperties.setVisionEnabled(false);
        assertTrue(runner.check().missingModels().isEmpty());
    }

    @Test
    public void healthCheck_unreachable_doesNotThrow() {
        llmProperties.setBaseUrl("http://127.0.0.1:1/v1");
        LlmHealthCheckRunner runner = new LlmHealthCheckRunner();
        ReflectionTestUtils.setField(runner, "llmProperties", llmProperties);
        ReflectionTestUtils.setField(runner, "openAiCompatibleLlmClient", new OpenAiCompatibleLlmClient(llmProperties));

        LlmHealthCheckRunner.HealthResult result = runner.check();
        assertFalse(result.reachable());
    }

    @Test
    public void badGatewayThenOk_retriedAndSucceeds() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        handler = request -> calls.incrementAndGet() == 1
                ? new Reply(502, "", 0)
                : Reply.ok(completion("{\"name\":\"abc\",\"values\":[]}"));

        Sample sample = client.generateStructured("s", "u", Sample.class);

        assertEquals("abc", sample.name());
        assertEquals(2, requests.size());
        // Still asks with json_schema: a 5xx is not a response_format rejection
        assertEquals("json_schema", requests.get(1).path("response_format").path("type").asText());
    }

    @Test
    public void badGatewayEveryTime_failsAfterAllAttempts_thenPausesUntilCleared() throws Exception {
        handler = request -> new Reply(502, "", 0);

        LlmException first = assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
        assertEquals(3, requests.size());
        assertTrue(first.getMessage().contains("502"), first.getMessage());
        assertTrue(first.getMessage().contains("tried 3 times"), first.getMessage());

        // Server marked unavailable: fails straight away without a request
        LlmException paused = assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
        assertEquals(3, requests.size());
        assertTrue(paused.getMessage().contains("LLM server unavailable"), paused.getMessage());

        // A reviewer retry clears the pause and really calls the server
        handler = request -> Reply.ok(completion("{\"name\":\"back\",\"values\":[]}"));
        client.clearUnavailable();
        assertEquals("back", client.generateStructured("s", "u", Sample.class).name());
        assertEquals(4, requests.size());
    }

    @Test
    public void cooldownOff_noPause() {
        llmProperties.setUnavailableCooldownSeconds(0);
        handler = request -> new Reply(503, "", 0);

        assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
        assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
        assertEquals(6, requests.size());
    }

    @Test
    public void serverErrorAndBadRequest_notRetried() throws Exception {
        handler = request -> new Reply(500, "{\"error\":\"boom\"}", 0);
        assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
        assertEquals(1, requests.size());

        // 4xx still only steps down the response format, never retries the same mode
        requests.clear();
        handler = request -> new Reply(400, "{\"error\":\"bad\"}", 0);
        assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
        assertEquals(3, requests.size());

        // Neither marks the server unavailable
        handler = request -> Reply.ok(completion("{\"name\":\"ok\",\"values\":[]}"));
        assertEquals("ok", client.generateStructured("s", "u", Sample.class).name());
    }

    @Test
    public void timeout_retried() throws Exception {
        llmProperties.setTimeoutSeconds(1);
        llmProperties.setTransientRetryDelaysSeconds(new ArrayList<>(List.of(0)));
        client = new OpenAiCompatibleLlmClient(llmProperties);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        handler = request -> calls.incrementAndGet() == 1
                ? new Reply(200, completion("{\"name\":\"late\",\"values\":[]}"), 2500)
                : Reply.ok(completion("{\"name\":\"quick\",\"values\":[]}"));

        assertEquals("quick", client.generateStructured("s", "u", Sample.class).name());
    }

    @Test
    public void connectionRefused_retriedThenFails() {
        llmProperties.setBaseUrl("http://127.0.0.1:1/v1");
        client = new OpenAiCompatibleLlmClient(llmProperties);

        LlmException ex = assertThrows(LlmException.class, () -> client.generateStructured("s", "u", Sample.class));
        assertTrue(ex.getMessage().contains("tried 3 times"), ex.getMessage());
    }

    @Test
    public void providerSelection() {
        LlmClient anthropic = mock(AnthropicLlmClient.class);
        LlmClient openai = mock(OpenAiCompatibleLlmClient.class);
        LlmProperties properties = new LlmProperties();

        assertSame(anthropic, LlmClientConfig.selectClient(properties, anthropic, openai));
        properties.setProvider(" OpenAI ");
        properties.setBaseUrl("http://mac-studio.local:8000/v1");
        assertSame(openai, LlmClientConfig.selectClient(properties, anthropic, openai));
        properties.setProvider("ANTHROPIC");
        assertSame(anthropic, LlmClientConfig.selectClient(properties, anthropic, openai));

        properties.setProvider("gemini");
        assertThrows(IllegalStateException.class, () -> LlmClientConfig.selectClient(properties, anthropic, openai));

        properties.setProvider("openai");
        properties.setBaseUrl("");
        properties.setEnabled(true);
        assertThrows(IllegalStateException.class, () -> LlmClientConfig.selectClient(properties, anthropic, openai));
        // Not checked while the LLM is disabled
        properties.setEnabled(false);
        assertSame(openai, LlmClientConfig.selectClient(properties, anthropic, openai));
    }
}
