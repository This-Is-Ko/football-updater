package com.ko.footballupdater.unit.photo;

import com.ko.footballupdater.configuration.PhotoProperties;
import com.ko.footballupdater.photo.InstagramGraphClient;
import com.ko.footballupdater.services.FacebookApiService;
import com.ko.footballupdater.utils.UpdateRunCache;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * In a player update run, each Instagram account or hashtag is read once however many players need a photo.
 */
public class InstagramGraphClientRunCacheTest {

    private static final String ACCOUNT_POSTS = """
            {"business_discovery": {"media": {"data": [
              {"id": "1", "media_type": "IMAGE", "media_url": "https://cdn/1.jpg", "timestamp": "2026-11-29T09:12:33+0000"}
            ]}}}
            """;

    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private volatile int status = 200;
    private volatile String body = ACCOUNT_POSTS;
    private InstagramGraphClient client;
    private UpdateRunCache runCache;

    @BeforeEach
    public void setup() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            String response = body;
            if (path.endsWith("/ig_hashtag_search")) {
                response = "{\"data\": [{\"id\": \"tag1\"}]}";
            } else if (path.endsWith("/recent_media")) {
                response = "{\"data\": []}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();

        FacebookApiService facebookApiService = mock(FacebookApiService.class);
        when(facebookApiService.instagramUserId()).thenReturn("123");
        when(facebookApiService.currentAccessToken()).thenReturn("token");
        runCache = new UpdateRunCache();

        client = new InstagramGraphClient();
        ReflectionTestUtils.setField(client, "facebookApiService", facebookApiService);
        ReflectionTestUtils.setField(client, "photoProperties", new PhotoProperties());
        ReflectionTestUtils.setField(client, "runCache", runCache);
        ReflectionTestUtils.setField(client, "graphBaseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    public void teardown() {
        server.stop(0);
    }

    @Test
    public void accountReadOncePerRun_forEveryPlayerInTheMatch() throws Exception {
        try (UpdateRunCache.Scope ignored = runCache.open()) {
            List<InstagramGraphClient.IgPost> first = client.accountPosts("matildas", 25);
            List<InstagramGraphClient.IgPost> second = client.accountPosts("Matildas", 25);
            client.accountPosts("matildas", 25);

            assertEquals(1, first.size());
            assertEquals(first, second);
            assertEquals(1, requests.get());

            client.accountPosts("socceroos", 25);
            assertEquals(2, requests.get());
        }
    }

    @Test
    public void nextRunReadsTheAccountAgain() throws Exception {
        try (UpdateRunCache.Scope ignored = runCache.open()) {
            client.accountPosts("matildas", 25);
        }
        try (UpdateRunCache.Scope ignored = runCache.open()) {
            client.accountPosts("matildas", 25);
        }
        assertEquals(2, requests.get());
    }

    @Test
    public void outsideARun_everyCallReadsTheAccount() throws Exception {
        client.accountPosts("matildas", 25);
        client.accountPosts("matildas", 25);
        assertEquals(2, requests.get());
    }

    @Test
    public void failingAccountIsTriedOncePerRun() {
        status = 400;
        body = "{\"error\": {\"message\": \"Application request limit reached\", \"code\": 4}}";
        try (UpdateRunCache.Scope ignored = runCache.open()) {
            Exception first = assertThrows(Exception.class, () -> client.accountPosts("matildas", 25));
            Exception second = assertThrows(Exception.class, () -> client.accountPosts("matildas", 25));

            assertEquals(first.getMessage(), second.getMessage());
            assertEquals(1, requests.get());
        }
    }

    @Test
    public void hashtagReadOncePerRun() throws Exception {
        try (UpdateRunCache.Scope ignored = runCache.open()) {
            client.hashtagPosts("#Matildas", 50);
            client.hashtagPosts("matildas", 50);
        }
        // One hashtag search and one recent_media read
        assertEquals(2, requests.get());
    }
}
