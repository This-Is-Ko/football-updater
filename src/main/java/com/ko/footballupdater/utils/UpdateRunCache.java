package com.ko.footballupdater.utils;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Remembers results of external calls for the length of one player update run, so a page or an Instagram account
 * shared by several players (teammates in the same match) is fetched once per run, not once per player.
 * <p>
 * A run is open on the thread that called {@link #open()} until the returned scope is closed. Outside a run every
 * call goes straight to its loader, so manual actions always see fresh data. Opening a run inside an open run joins
 * the outer one.
 */
@Component
public class UpdateRunCache {

    @FunctionalInterface
    public interface Loader<T, E extends Exception> {
        T load() throws E;
    }

    /**
     * Closing ends the run and drops what it cached. Closing a scope that joined an outer run does nothing.
     */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    private record Failure(Exception exception) {
    }

    private final ThreadLocal<Map<String, Object>> current = new ThreadLocal<>();

    public Scope open() {
        if (current.get() != null) {
            return () -> { };
        }
        current.set(new HashMap<>());
        return current::remove;
    }

    public boolean isOpen() {
        return current.get() != null;
    }

    /**
     * The cached value for key in this run, or the loader's result (cached when it succeeds).
     * Failures are not cached, so the next call tries again.
     */
    @SuppressWarnings("unchecked")
    public <T, E extends Exception> T get(String key, Loader<T, E> loader) throws E {
        Map<String, Object> cache = current.get();
        if (cache == null) {
            return loader.load();
        }
        Object cached = cache.get(key);
        if (cached != null && !(cached instanceof Failure)) {
            return (T) cached;
        }
        T value = loader.load();
        if (value != null) {
            cache.put(key, value);
        }
        return value;
    }

    /**
     * Like {@link #get}, but a failure is cached too and thrown again for the rest of the run, for calls that
     * should be tried once per run (an unreadable or rate-limited account).
     */
    @SuppressWarnings("unchecked")
    public <T> T getCachingFailures(String key, Loader<T, Exception> loader) throws Exception {
        Map<String, Object> cache = current.get();
        if (cache == null) {
            return loader.load();
        }
        Object cached = cache.get(key);
        if (cached instanceof Failure failure) {
            throw failure.exception();
        }
        if (cached != null) {
            return (T) cached;
        }
        try {
            T value = loader.load();
            if (value != null) {
                cache.put(key, value);
            }
            return value;
        } catch (Exception ex) {
            cache.put(key, new Failure(ex));
            throw ex;
        }
    }
}
