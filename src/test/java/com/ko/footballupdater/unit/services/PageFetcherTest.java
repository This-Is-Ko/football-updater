package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.configuration.FetchProperties;
import com.ko.footballupdater.utils.PageFetcher;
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
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

public class PageFetcherTest {

    private static final String SOFASCORE_URL = "https://www.sofascore.com/api/v1/player/154933/events/last/0";

    private HttpServer server;
    private FetchProperties properties;
    private final AtomicReference<String> requestedUrl = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String body = "{\"events\":[{\"id\":1}]}";
    private volatile String fetchError = null;

    @BeforeEach
    public void setup() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/fetch", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            requestedUrl.set(URLDecoder.decode(query.substring("url=".length()), StandardCharsets.UTF_8));
            if (fetchError != null) {
                exchange.getResponseHeaders().add("X-Fetch-Error", fetchError);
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
    }

    @AfterEach
    public void teardown() {
        server.stop(0);
    }

    @Test
    public void proxiedHost_returnsBodyAsDocumentText() throws Exception {
        Document doc = new PageFetcher(properties).fetch(SOFASCORE_URL);

        assertEquals(SOFASCORE_URL, requestedUrl.get());
        assertEquals("{\"events\":[{\"id\":1}]}", doc.body().text());
        assertEquals(SOFASCORE_URL, doc.location());
    }

    @Test
    public void proxiedHost_upstreamErrorBecomesHttpStatusException() {
        status = 403;
        body = "blocked";

        HttpStatusException ex = assertThrows(HttpStatusException.class, () -> new PageFetcher(properties).fetch(SOFASCORE_URL));

        assertEquals(403, ex.getStatusCode());
        assertEquals(SOFASCORE_URL, ex.getUrl());
    }

    @Test
    public void proxyOwnErrorBecomesIoException() {
        status = 502;
        fetchError = "upstream request failed: Timeout";

        IOException ex = assertThrows(IOException.class, () -> new PageFetcher(properties).fetch(SOFASCORE_URL));

        assertTrue(!(ex instanceof HttpStatusException));
        assertTrue(ex.getMessage().contains("upstream request failed"));
    }

    @Test
    public void hostNotListed_isFetchedDirectly() throws Exception {
        String fotmobUrl = "https://www.fotmob.com/api/matchDetails?matchId=1";
        Document direct = new Document(fotmobUrl);
        try (MockedStatic<Jsoup> jsoup = mockStatic(Jsoup.class)) {
            Connection connection = mock(Connection.class);
            jsoup.when(() -> Jsoup.connect(fotmobUrl)).thenReturn(connection);
            when(connection.ignoreContentType(anyBoolean())).thenReturn(connection);
            when(connection.get()).thenReturn(direct);

            assertSame(direct, new PageFetcher(properties).fetch(fotmobUrl));
        }
        assertNull(requestedUrl.get());
    }

    @Test
    public void noProxyUrl_isFetchedDirectly() throws Exception {
        properties.setProxyUrl("");
        Document direct = new Document(SOFASCORE_URL);
        try (MockedStatic<Jsoup> jsoup = mockStatic(Jsoup.class)) {
            Connection connection = mock(Connection.class);
            jsoup.when(() -> Jsoup.connect(SOFASCORE_URL)).thenReturn(connection);
            when(connection.ignoreContentType(anyBoolean())).thenReturn(connection);
            when(connection.get()).thenReturn(direct);

            assertSame(direct, new PageFetcher(properties).fetch(SOFASCORE_URL));
        }
        assertNull(requestedUrl.get());
    }

    @Test
    public void proxyHostsMatchIgnoringCase() throws Exception {
        properties.setProxyHosts(List.of(" WWW.Sofascore.com "));

        new PageFetcher(properties).fetch(SOFASCORE_URL);

        assertEquals(SOFASCORE_URL, requestedUrl.get());
    }
}
