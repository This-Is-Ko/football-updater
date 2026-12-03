package com.ko.footballupdater.utils;

import com.ko.footballupdater.configuration.FetchProperties;
import lombok.extern.slf4j.Slf4j;

import java.io.InterruptedIOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;

/**
 * Keeps requests to each data source site apart, and pauses a site that answers with a block status.
 * State is per site and shared by every thread, since all of them use the same IP address.
 */
@Slf4j
public class HostRateLimiter {

    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private static final class SiteState {
        long nextAllowedAt;
        long blockedUntil;
        int blockStatus;
    }

    private final FetchProperties properties;
    private final LongSupplier clock;
    private final Sleeper sleeper;
    private final Map<String, SiteState> sites = new ConcurrentHashMap<>();

    public HostRateLimiter(FetchProperties properties) {
        this(properties, System::currentTimeMillis, Thread::sleep);
    }

    public HostRateLimiter(FetchProperties properties, LongSupplier clock, Sleeper sleeper) {
        this.properties = properties;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /**
     * The site a host belongs to, its last two labels: api.sofascore.com and www.sofascore.com are sofascore.com.
     */
    public static String siteOf(String host) {
        if (host == null || host.isBlank()) {
            return null;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        String[] labels = lower.split("\\.");
        if (labels.length <= 2) {
            return lower;
        }
        return labels[labels.length - 2] + "." + labels[labels.length - 1];
    }

    /**
     * Wait for this site's turn. Throws straight away, without waiting, while the site is paused.
     */
    public void acquire(String host, String url) throws SiteBlockedException, InterruptedIOException {
        String site = siteOf(host);
        if (site == null) {
            return;
        }
        SiteState state = sites.computeIfAbsent(site, key -> new SiteState());
        long wait;
        synchronized (state) {
            long now = clock.getAsLong();
            throwIfBlocked(site, state, url, now);
            // Reserve the next slot, then sleep outside the lock so other sites aren't held up
            long start = Math.max(now, state.nextAllowedAt);
            state.nextAllowedAt = start + intervalFor(site) + jitter();
            wait = start - now;
        }
        if (wait > 0) {
            try {
                sleeper.sleep(wait);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted while waiting to fetch " + url);
            }
            synchronized (state) {
                // The site may have been paused while this request waited
                throwIfBlocked(site, state, url, clock.getAsLong());
            }
        }
    }

    public boolean isBlockStatus(int status) {
        return properties.getBlockStatusCodes().contains(status);
    }

    /**
     * Pause the site after a block status, for Retry-After if given (within the maximum) or the default cooldown.
     * @return the exception to throw for this response
     */
    public SiteBlockedException block(String host, String url, int status, String retryAfter) {
        String site = siteOf(host);
        long now = clock.getAsLong();
        long cooldown = cooldownMillis(retryAfter, now);
        SiteState state = sites.computeIfAbsent(site != null ? site : "", key -> new SiteState());
        Instant until;
        synchronized (state) {
            state.blockedUntil = Math.max(state.blockedUntil, now + cooldown);
            state.blockStatus = status;
            until = Instant.ofEpochMilli(state.blockedUntil);
        }
        log.atWarn().setMessage("HTTP " + status + " from " + site + " - pausing requests to it until " + until
                + (retryAfter != null ? " (Retry-After: " + retryAfter + ")" : "")).log();
        return new SiteBlockedException(site, status, url, until);
    }

    private void throwIfBlocked(String site, SiteState state, String url, long now) throws SiteBlockedException {
        if (state.blockedUntil > now) {
            throw new SiteBlockedException(site, state.blockStatus, url, Instant.ofEpochMilli(state.blockedUntil));
        }
    }

    private long intervalFor(String site) {
        Integer override = properties.getSiteMinIntervalMillis().get(site);
        return Math.max(0, override != null ? override : properties.getMinIntervalMillis());
    }

    private long jitter() {
        int max = properties.getJitterMillis();
        return max > 0 ? ThreadLocalRandom.current().nextLong(max + 1L) : 0;
    }

    long cooldownMillis(String retryAfter, long now) {
        long max = Duration.ofMinutes(properties.getMaxBlockCooldownMinutes()).toMillis();
        long fallback = Duration.ofMinutes(properties.getBlockCooldownMinutes()).toMillis();
        Long requested = parseRetryAfter(retryAfter, now);
        long cooldown = requested != null && requested > 0 ? requested : fallback;
        return Math.min(cooldown, max);
    }

    /**
     * Retry-After as delay seconds or an HTTP date, in milliseconds from now. Null when missing or unreadable.
     */
    static Long parseRetryAfter(String value, long now) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        try {
            return Duration.ofSeconds(Long.parseLong(trimmed)).toMillis();
        } catch (NumberFormatException ignored) {
            // Not seconds, try a date
        }
        try {
            return ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now;
        } catch (Exception ignored) {
            return null;
        }
    }
}
