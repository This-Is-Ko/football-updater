package com.ko.footballupdater.utils;

import lombok.Getter;
import org.jsoup.HttpStatusException;

import java.time.Instant;

/**
 * A site answered with a block status (403 or 429 by default), so requests to it are paused until
 * {@link #getBlockedUntil()}. Thrown for the response that started the pause and, without any network request,
 * for every later request to that site during it.
 */
@Getter
public class SiteBlockedException extends HttpStatusException {

    private final String site;

    private final Instant blockedUntil;

    public SiteBlockedException(String site, int statusCode, String url, Instant blockedUntil) {
        super("Requests to " + site + " are paused until " + blockedUntil + " after HTTP " + statusCode, statusCode, url);
        this.site = site;
        this.blockedUntil = blockedUntil;
    }
}
