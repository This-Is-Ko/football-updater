package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.configuration.FetchProperties;
import com.ko.footballupdater.utils.HostRateLimiter;
import com.ko.footballupdater.utils.PageFetcher;
import com.ko.footballupdater.utils.SiteBlockedException;
import com.ko.footballupdater.utils.UpdateRunCache;
import com.sun.net.httpserver.HttpServer;
import org.jsoup.Connection;
import org.jsoup.HttpStatusException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

public class PageFetcherTest {

    private static final String SOFASCORE_URL = "https://www.sofascore.com/api/v1/player/154933/events/last/0";

    private HttpServer server;
    private FetchProperties properties;
    private final AtomicReference<String> requestedUrl = new AtomicReference<>();
    private final AtomicInteger requestCount = new AtomicInteger();
    private volatile String retryAfter = null;
    // Fake time: sleeping moves the clock forward instead of waiting
    private final AtomicLong now = new AtomicLong(1_000_000L);
    private final List<Long> sleeps = new ArrayList<>();
    private UpdateRunCache runCache;
    private volatile int status = 200;
    private volatile String body = "{\"events\":[{\"id\":1}]}";
    private volatile String fetchError = null;

    @BeforeEach
    public void setup() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/fetch", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            requestedUrl.set(URLDecoder.decode(query.substring("url=".length()), StandardCharsets.UTF_8));
            requestCount.incrementAndGet();
            if (fetchError != null) {
                exchange.getResponseHeaders().add("X-Fetch-Error", fetchError);
            }
            if (retryAfter != null) {
                exchange.getResponseHeaders().add("Retry-After", retryAfter);
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        properties = new FetchProperties();
        properties.setProxyUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        properties.setReadTimeoutMillis(2000);
        properties.setJitterMillis(0);
        runCache = new UpdateRunCache();
    }

    private PageFetcher fetcher() {
        HostRateLimiter limiter = new HostRateLimiter(properties, now::get, millis -> {
            sleeps.add(millis);
            now.addAndGet(millis);
        });
        return new PageFetcher(properties, runCache, limiter);
    }

    private static Connection directConnection(int status, String body, String retryAfter) throws IOException {
        Connection connection = mock(Connection.class);
        Connection.Response response = mock(Connection.Response.class);
        when(connection.ignoreContentType(anyBoolean())).thenReturn(connection);
        when(connection.ignoreHttpErrors(anyBoolean())).thenReturn(connection);
        when(connection.execute()).thenReturn(response);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(response.header("Retry-After")).thenReturn(retryAfter);
        return connection;
    }

    @AfterEach
    public void teardown() {
        server.stop(0);
    }

    @Test
    public void proxiedHost_returnsBodyAsDocumentText() throws Exception {
        Document doc = fetcher().fetch(SOFASCORE_URL);

        assertEquals(SOFASCORE_URL, requestedUrl.get());
        assertEquals("{\"events\":[{\"id\":1}]}", doc.body().text());
        assertEquals(SOFASCORE_URL, doc.location());
    }

    @Test
    public void proxiedHost_upstreamErrorBecomesHttpStatusException() {
        status = 403;
        body = "blocked";

        HttpStatusException ex = assertThrows(HttpStatusException.class, () -> fetcher().fetch(SOFASCORE_URL));

        assertEquals(403, ex.getStatusCode());
        assertEquals(SOFASCORE_URL, ex.getUrl());
    }

    @Test
    public void proxyOwnErrorBecomesIoException() {
        status = 502;
        fetchError = "upstream request failed: Timeout";

        IOException ex = assertThrows(IOException.class, () -> fetcher().fetch(SOFASCORE_URL));

        assertTrue(!(ex instanceof HttpStatusException));
        assertTrue(ex.getMessage().contains("upstream request failed"));
    }

    @Test
    public void hostNotListed_isFetchedDirectly() throws Exception {
        String fotmobUrl = "https://www.fotmob.com/api/matchDetails?matchId=1";
        Connection connection = directConnection(200, "{\"general\":{}}", null);
        try (MockedStatic<Jsoup> jsoup = mockStatic(Jsoup.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            jsoup.when(() -> Jsoup.connect(fotmobUrl)).thenReturn(connection);

            Document doc = fetcher().fetch(fotmobUrl);

            assertEquals("{\"general\":{}}", doc.body().text());
            assertEquals(fotmobUrl, doc.location());
        }
        assertNull(requestedUrl.get());
    }

    @Test
    public void noProxyUrl_isFetchedDirectly() throws Exception {
        properties.setProxyUrl("");
        Connection connection = directConnection(200, "direct body", null);
        try (MockedStatic<Jsoup> jsoup = mockStatic(Jsoup.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            jsoup.when(() -> Jsoup.connect(SOFASCORE_URL)).thenReturn(connection);

            assertEquals("direct body", fetcher().fetch(SOFASCORE_URL).body().text());
        }
        assertNull(requestedUrl.get());
    }

    @Test
    public void proxyHostsMatchIgnoringCase() throws Exception {
        properties.setProxyHosts(List.of(" WWW.Sofascore.com "));

        fetcher().fetch(SOFASCORE_URL);

        assertEquals(SOFASCORE_URL, requestedUrl.get());
    }
    @Test
    public void requestsToTheSameSiteAreSpacedOut() throws Exception {
        properties.setMinIntervalMillis(2500);
        PageFetcher fetcher = fetcher();

        fetcher.fetch(SOFASCORE_URL);
        // api. and www. are the same site
        fetcher.fetch("https://api.sofascore.com/api/v1/event/1/incidents");
        fetcher.fetch("https://www.sofascore.com/api/v1/event/2/incidents");

        assertEquals(List.of(2500L, 2500L), sleeps);
        assertEquals(3, requestCount.get());
    }

    @Test
    public void siteIntervalOverrideIsUsed() throws Exception {
        properties.setMinIntervalMillis(1000);
        properties.getSiteMinIntervalMillis().put("sofascore.com", 7000);
        PageFetcher fetcher = fetcher();

        fetcher.fetch(SOFASCORE_URL);
        fetcher.fetch("https://www.sofascore.com/api/v1/event/2/incidents");

        assertEquals(List.of(7000L), sleeps);
    }

    @Test
    public void noWaitOnceTheIntervalHasPassed() throws Exception {
        properties.setMinIntervalMillis(2500);
        PageFetcher fetcher = fetcher();

        fetcher.fetch(SOFASCORE_URL);
        now.addAndGet(5000);
        fetcher.fetch("https://www.sofascore.com/api/v1/event/2/incidents");

        assertTrue(sleeps.isEmpty());
    }

    @Test
    public void rateLimitedSiteIsPausedForRetryAfter() throws Exception {
        status = 429;
        retryAfter = "120";
        PageFetcher fetcher = fetcher();

        SiteBlockedException first = assertThrows(SiteBlockedException.class, () -> fetcher.fetch(SOFASCORE_URL));
        assertEquals(429, first.getStatusCode());
        assertEquals(Instant.ofEpochMilli(now.get() + 120_000), first.getBlockedUntil());
        assertEquals(1, requestCount.get());

        // During the pause nothing reaches the network, for any page of the site
        status = 200;
        SiteBlockedException second = assertThrows(SiteBlockedException.class,
                () -> fetcher.fetch("https://api.sofascore.com/api/v1/event/1/incidents"));
        assertEquals("sofascore.com", second.getSite());
        assertEquals(1, requestCount.get());

        // After it, requests go out again
        now.addAndGet(120_001);
        fetcher.fetch(SOFASCORE_URL);
        assertEquals(2, requestCount.get());
    }

    @Test
    public void forbiddenWithoutRetryAfterUsesDefaultCooldown() {
        status = 403;
        properties.setBlockCooldownMinutes(30);
        long start = now.get();

        SiteBlockedException ex = assertThrows(SiteBlockedException.class, () -> fetcher().fetch(SOFASCORE_URL));

        assertEquals(Instant.ofEpochMilli(start + 30 * 60_000L), ex.getBlockedUntil());
    }

    @Test
    public void retryAfterIsCappedAtTheMaximum() {
        status = 429;
        retryAfter = "999999";
        properties.setMaxBlockCooldownMinutes(60);
        long start = now.get();

        SiteBlockedException ex = assertThrows(SiteBlockedException.class, () -> fetcher().fetch(SOFASCORE_URL));

        assertEquals(Instant.ofEpochMilli(start + 60 * 60_000L), ex.getBlockedUntil());
    }

    @Test
    public void pausingOneSiteLeavesOthersAlone() throws Exception {
        status = 429;
        PageFetcher fetcher = fetcher();
        assertThrows(SiteBlockedException.class, () -> fetcher.fetch(SOFASCORE_URL));

        String fotmobUrl = "https://www.fotmob.com/api/matchDetails?matchId=1";
        Connection connection = directConnection(200, "ok", null);
        try (MockedStatic<Jsoup> jsoup = mockStatic(Jsoup.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            jsoup.when(() -> Jsoup.connect(fotmobUrl)).thenReturn(connection);
            assertEquals("ok", fetcher.fetch(fotmobUrl).body().text());
        }
    }

    @Test
    public void directFetchBlockStatusPausesTheSite() throws Exception {
        String fotmobUrl = "https://www.fotmob.com/api/matchDetails?matchId=1";
        Connection connection = directConnection(429, "slow down", "60");
        PageFetcher fetcher = fetcher();
        try (MockedStatic<Jsoup> jsoup = mockStatic(Jsoup.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            jsoup.when(() -> Jsoup.connect(fotmobUrl)).thenReturn(connection);

            SiteBlockedException ex = assertThrows(SiteBlockedException.class, () -> fetcher.fetch(fotmobUrl));
            assertEquals(Instant.ofEpochMilli(now.get() + 60_000), ex.getBlockedUntil());

            assertThrows(SiteBlockedException.class, () -> fetcher.fetch("https://www.fotmob.com/api/matchDetails?matchId=2"));
            jsoup.verify(() -> Jsoup.connect(anyString()), org.mockito.Mockito.times(1));
        }
    }

    @Test
    public void directFetchOtherErrorIsHttpStatusExceptionWithoutPause() throws Exception {
        String fotmobUrl = "https://www.fotmob.com/api/matchDetails?matchId=1";
        Connection connection = directConnection(404, "not found", null);
        PageFetcher fetcher = fetcher();
        try (MockedStatic<Jsoup> jsoup = mockStatic(Jsoup.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            jsoup.when(() -> Jsoup.connect(fotmobUrl)).thenReturn(connection);

            HttpStatusException ex = assertThrows(HttpStatusException.class, () -> fetcher.fetch(fotmobUrl));
            assertEquals(404, ex.getStatusCode());
            assertTrue(!(ex instanceof SiteBlockedException));
            assertThrows(HttpStatusException.class, () -> fetcher.fetch(fotmobUrl));
            jsoup.verify(() -> Jsoup.connect(anyString()), org.mockito.Mockito.times(2));
        }
    }

    @Test
    public void sameUrlInOneRunIsFetchedOnce() throws Exception {
        PageFetcher fetcher = fetcher();
        try (UpdateRunCache.Scope ignored = runCache.open()) {
            Document first = fetcher.fetch(SOFASCORE_URL);
            Document second = fetcher.fetch(SOFASCORE_URL);

            assertEquals(first.body().text(), second.body().text());
            // Each caller gets its own Document
            assertTrue(first != second);
        }
        assertEquals(1, requestCount.get());
        assertTrue(sleeps.isEmpty());
    }

    @Test
    public void cacheEndsWithTheRun() throws Exception {
        PageFetcher fetcher = fetcher();
        try (UpdateRunCache.Scope ignored = runCache.open()) {
            fetcher.fetch(SOFASCORE_URL);
        }
        try (UpdateRunCache.Scope ignored = runCache.open()) {
            fetcher.fetch(SOFASCORE_URL);
        }
        assertEquals(2, requestCount.get());
    }

    @Test
    public void nothingIsCachedOutsideARun() throws Exception {
        PageFetcher fetcher = fetcher();
        fetcher.fetch(SOFASCORE_URL);
        fetcher.fetch(SOFASCORE_URL);
        assertEquals(2, requestCount.get());
    }

    @Test
    public void failuresAreNotCachedInARun() throws Exception {
        PageFetcher fetcher = fetcher();
        try (UpdateRunCache.Scope ignored = runCache.open()) {
            status = 500;
            assertThrows(HttpStatusException.class, () -> fetcher.fetch(SOFASCORE_URL));
            status = 200;
            assertEquals("{\"events\":[{\"id\":1}]}", fetcher.fetch(SOFASCORE_URL).body().text());
        }
        assertEquals(2, requestCount.get());
    }
}
