package com.ko.footballupdater.utils;

import com.ko.footballupdater.configuration.FetchProperties;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Connection;
import org.jsoup.HttpStatusException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;

/**
 * Fetches a data source page as a Jsoup {@link Document}, directly or through the web-fetcher proxy
 * (see {@link FetchProperties}). Either way a non-2xx upstream status becomes a {@link HttpStatusException},
 * so callers handle errors the same as before.
 * <p>
 * To avoid getting the IP blocked:
 * <ul>
 *     <li>requests to the same site are spaced out ({@link HostRateLimiter})</li>
 *     <li>a block status (403/429) pauses the whole site, and requests during the pause throw
 *     {@link SiteBlockedException} without reaching the network</li>
 *     <li>during a player update run, a URL already fetched in the run is served from {@link UpdateRunCache}</li>
 * </ul>
 */
@Slf4j
@Component
public class PageFetcher {

    private final FetchProperties properties;

    private final UpdateRunCache runCache;

    private final HostRateLimiter rateLimiter;

    private volatile HttpClient httpClient;

    @Autowired
    public PageFetcher(FetchProperties properties, UpdateRunCache runCache) {
        this(properties, runCache, new HostRateLimiter(properties));
    }

    public PageFetcher(FetchProperties properties) {
        this(properties, new UpdateRunCache());
    }

    public PageFetcher(FetchProperties properties, UpdateRunCache runCache, HostRateLimiter rateLimiter) {
        this.properties = properties;
        this.runCache = runCache;
        this.rateLimiter = rateLimiter;
    }

    /**
     * Fetch a page. JSON and other non-HTML bodies are kept as the body text, like Jsoup's ignoreContentType.
     */
    public Document fetch(String url) throws IOException {
        // Cache the body, not the Document, so each caller parses its own copy
        String body = runCache.get("page:" + url, () -> load(url));
        return Jsoup.parse(body, url);
    }

    private String load(String url) throws IOException {
        String host = hostOf(url);
        rateLimiter.acquire(host, url);
        return usesProxy(host) ? fetchThroughProxy(url, host) : fetchDirectly(url, host);
    }

    boolean usesProxy(String host) {
        String proxyUrl = properties.getProxyUrl();
        if (proxyUrl == null || proxyUrl.isBlank() || host == null) {
            return false;
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        return properties.getProxyHosts().stream().anyMatch(h -> h.trim().toLowerCase(Locale.ROOT).equals(lowerHost));
    }

    private static String hostOf(String url) {
        try {
            return URI.create(url).getHost();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private String fetchDirectly(String url, String host) throws IOException {
        Connection.Response response = Jsoup.connect(url)
                .ignoreContentType(true)
                .ignoreHttpErrors(true)
                .execute();
        checkStatus(response.statusCode(), response.header("Retry-After"), url, host);
        return response.body();
    }

    private String fetchThroughProxy(String url, String host) throws IOException {
        String base = properties.getProxyUrl().replaceAll("/+$", "");
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(base + "/fetch?url=" + URLEncoder.encode(url, StandardCharsets.UTF_8)))
                .timeout(Duration.ofMillis(properties.getReadTimeoutMillis()))
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            response = client().send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while fetching " + url + " through proxy", ex);
        }

        String fetchError = response.headers().firstValue("X-Fetch-Error").orElse(null);
        if (fetchError != null) {
            // The proxy itself failed or refused the url
            throw new IOException("Fetch proxy error (" + response.statusCode() + "): " + fetchError + " for " + url);
        }
        checkStatus(response.statusCode(), response.headers().firstValue("Retry-After").orElse(null), url, host);
        return response.body();
    }

    private void checkStatus(int status, String retryAfter, String url, String host) throws HttpStatusException {
        if (status >= 200 && status < 300) {
            return;
        }
        if (rateLimiter.isBlockStatus(status)) {
            throw rateLimiter.block(host, url, status, retryAfter);
        }
        throw new HttpStatusException("HTTP error fetching URL", status, url);
    }

    private HttpClient client() {
        HttpClient client = httpClient;
        if (client == null) {
            synchronized (this) {
                client = httpClient;
                if (client == null) {
                    client = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofMillis(properties.getConnectTimeoutMillis()))
                            .build();
                    httpClient = client;
                }
            }
        }
        return client;
    }
}
