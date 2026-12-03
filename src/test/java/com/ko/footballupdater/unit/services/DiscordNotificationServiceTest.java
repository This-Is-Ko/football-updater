package com.ko.footballupdater.unit.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ko.footballupdater.configuration.DiscordProperties;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.services.DiscordNotificationService;
import com.ko.footballupdater.services.ReviewLinkService;
import com.ko.footballupdater.unit.llm.LlmTestData;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class DiscordNotificationServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @InjectMocks
    private DiscordNotificationService service;

    @Mock
    private ReviewLinkService reviewLinkService;

    private final DiscordProperties properties = new DiscordProperties();

    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<Integer> statuses = new CopyOnWriteArrayList<>();
    private final List<Long> sleeps = new ArrayList<>();

    @BeforeEach
    public void setup() throws Exception {
        MockitoAnnotations.openMocks(this);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "discordProperties", properties);
        service.setSleeper(sleeps::add);

        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        AtomicInteger call = new AtomicInteger();
        server.createContext("/api/webhooks/1/token", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int index = call.getAndIncrement();
            int status = index < statuses.size() ? statuses.get(index) : 204;
            if (status == 429) {
                byte[] body = "{\"retry_after\": 0.25, \"global\": false}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, body.length);
                exchange.getResponseBody().write(body);
            } else {
                exchange.sendResponseHeaders(status, -1);
            }
            exchange.close();
        });
        server.start();
        properties.setWebhookUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/api/webhooks/1/token");
        properties.setTimeoutMillis(5_000);

        when(reviewLinkService.isEnabled()).thenReturn(true);
        when(reviewLinkService.reviewQueueUrl()).thenReturn("https://updater.example.com/posts/review");
        when(reviewLinkService.issueLink(any())).thenAnswer(inv -> "https://updater.example.com/review/tok-" + ((Post) inv.getArgument(0)).getId());
    }

    @AfterEach
    public void tearDown() {
        server.stop(0);
    }

    private static Post pending(int id, String name) {
        Post post = LlmTestData.post(id, name);
        post.setDraftStatus(DraftStatus.PENDING_REVIEW);
        return post;
    }

    @Test
    public void sendNewPosts_sendsReviewLinkPerPendingDraft() throws Exception {
        Post approved = LlmTestData.post(2, "Sam Hale");
        approved.setDraftStatus(DraftStatus.APPROVED);

        assertTrue(service.sendNewPosts(List.of(pending(1, "Jamie Rivers"), approved)));

        assertEquals(1, bodies.size());
        JsonNode body = MAPPER.readTree(bodies.get(0));
        assertTrue(body.get("content").asText().startsWith("2 new posts are ready"));
        assertTrue(body.get("content").asText().contains("https://updater.example.com/posts/review"));
        assertEquals(0, body.get("allowed_mentions").get("parse").size());
        JsonNode first = body.get("embeds").get(0);
        assertEquals("Jamie Rivers", first.get("title").asText());
        assertEquals("https://updater.example.com/review/tok-1", first.get("url").asText());
        assertTrue(first.get("fields").get(0).get("value").asText().startsWith("Northfield FC 3-1 Southport United"));
        // Approved draft gets no link
        assertFalse(body.get("embeds").get(1).has("url"));
        verify(reviewLinkService).issueLink(any());
    }

    @Test
    public void sendNewPosts_splitsIntoMessagesOfTenEmbeds() throws Exception {
        List<Post> posts = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            posts.add(pending(i, "Player " + i));
        }

        assertTrue(service.sendNewPosts(posts));

        assertEquals(2, bodies.size());
        JsonNode first = MAPPER.readTree(bodies.get(0));
        JsonNode second = MAPPER.readTree(bodies.get(1));
        assertEquals(10, first.get("embeds").size());
        assertTrue(first.get("content").asText().startsWith("12 new posts"));
        assertEquals(2, second.get("embeds").size());
        assertFalse(second.has("content"));
    }

    @Test
    public void sendNewPosts_rateLimited_waitsAndRetriesOnce() {
        statuses.add(429);

        assertTrue(service.sendNewPosts(List.of(pending(1, "Jamie Rivers"))));

        assertEquals(2, bodies.size());
        assertEquals(List.of(250L), sleeps);
    }

    @Test
    public void sendNewPosts_serverError_returnsFalse() {
        statuses.add(500);

        assertFalse(service.sendNewPosts(List.of(pending(1, "Jamie Rivers"))));
        assertEquals(1, bodies.size());
    }

    @Test
    public void sendNewPosts_unreachable_returnsFalse() {
        server.stop(0);

        assertFalse(service.sendNewPosts(List.of(pending(1, "Jamie Rivers"))));
    }

    @Test
    public void sendNewPosts_blankUrl_sendsNothing() {
        properties.setWebhookUrl(" ");

        assertFalse(service.isActive());
        assertFalse(service.sendNewPosts(List.of(pending(1, "Jamie Rivers"))));
        assertTrue(bodies.isEmpty());
        verify(reviewLinkService, never()).issueLink(any());
    }

    @Test
    public void sendNewPosts_disabled_sendsNothing() {
        properties.setEnabled(false);

        assertFalse(service.sendNewPosts(List.of(pending(1, "Jamie Rivers"))));
        assertTrue(bodies.isEmpty());
    }

    @Test
    public void sendNewPosts_noPosts_sendsNothing() {
        assertFalse(service.sendNewPosts(List.of()));
        assertTrue(bodies.isEmpty());
    }
}
