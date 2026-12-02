package com.ko.footballupdater.configuration;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * How data source pages are fetched. With no proxy URL every page is fetched directly with Jsoup.
 * With a proxy URL, pages on the listed hosts go through the web-fetcher service, which makes the request
 * with a real browser's TLS fingerprint (sites such as Sofascore reject Java's).
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "fetch")
public class FetchProperties {

    /**
     * Base URL of the web-fetcher service, e.g. http://web-fetcher:8002. Empty fetches directly.
     */
    private String proxyUrl = "";

    /**
     * Hosts whose pages go through the proxy. Other hosts are always fetched directly.
     */
    private List<String> proxyHosts = new ArrayList<>(List.of("api.sofascore.com", "www.sofascore.com"));

    private int connectTimeoutMillis = 3000;

    /**
     * Time allowed for the proxy to answer, including its own upstream request.
     */
    private int readTimeoutMillis = 30000;
}
