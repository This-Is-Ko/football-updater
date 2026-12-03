package com.ko.footballupdater.configuration;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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

    /**
     * Least time between two requests to the same site (api.sofascore.com and www.sofascore.com are one site).
     */
    private int minIntervalMillis = 2500;

    /**
     * Up to this much random time is added to each gap, so requests don't arrive on a fixed beat.
     */
    private int jitterMillis = 1500;

    /**
     * Per-site gaps that replace minIntervalMillis, keyed by site such as fbref.com. In properties files the key
     * needs brackets: fetch.siteMinIntervalMillis[fbref.com]=6500
     */
    private Map<String, Integer> siteMinIntervalMillis = new HashMap<>(Map.of("fbref.com", 6500));

    /**
     * Statuses that mean the site is rate limiting or blocking us. Requests to that site then pause.
     */
    private List<Integer> blockStatusCodes = new ArrayList<>(List.of(403, 429));

    /**
     * How long requests to a site pause after a block status without a Retry-After header.
     */
    private int blockCooldownMinutes = 30;

    /**
     * Longest pause, whatever Retry-After asks for.
     */
    private int maxBlockCooldownMinutes = 360;
}
