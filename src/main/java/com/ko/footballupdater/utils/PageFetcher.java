package com.ko.footballupdater.utils;

import com.ko.footballupdater.configuration.FetchProperties;
import lombok.extern.slf4j.Slf4j;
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
 */
@Slf4j
@Component
public class PageFetcher {

    @Autowired
    private FetchProperties properties;

    private volatile HttpClient httpClient;

    public PageFetcher() {
    }

    public PageFetcher(FetchProperties properties) {
        this.properties = properties;
    }

    /**
     * Fetch a page. JSON and other non-HTML bodies are kept as the body text, like Jsoup's ignoreContentType.
     */
    public Document fetch(String url) throws IOException {
        if (!usesProxy(url)) {
            return Jsoup.connect(url).ignoreContentType(true).get();
        }
        return fetchThroughProxy(url);
    }

    boolean usesProxy(String url) {
        String proxyUrl = properties.getProxyUrl();
        if (proxyUrl == null || proxyUrl.isBlank()) {
            return false;
        }
        String host;
        try {
            host = URI.create(url).getHost();
        } catch (IllegalArgumentException ex) {
            return false;
        }
        if (host == null) {
            return false;
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        return properties.getProxyHosts().stream().anyMatch(h -> h.trim().toLowerCase(Locale.ROOT).equals(lowerHost));
    }

    private Document fetchThroughProxy(String url) throws IOException {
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
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw new HttpStatusException("HTTP error fetching URL", status, url);
        }
        return Jsoup.parse(response.body(), url);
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
