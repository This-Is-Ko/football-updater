package com.ko.footballupdater.unit.utils;

import com.ko.footballupdater.utils.UpdateRunCache;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class UpdateRunCacheTest {

    private final UpdateRunCache cache = new UpdateRunCache();
    private final AtomicInteger loads = new AtomicInteger();

    private String load() {
        return "value " + loads.incrementAndGet();
    }

    @Test
    public void outsideARun_alwaysLoads() {
        assertEquals("value 1", cache.get("k", this::load));
        assertEquals("value 2", cache.get("k", this::load));
    }

    @Test
    public void inARun_loadsOncePerKey() {
        try (UpdateRunCache.Scope ignored = cache.open()) {
            assertEquals("value 1", cache.get("k", this::load));
            assertEquals("value 1", cache.get("k", this::load));
            assertEquals("value 2", cache.get("other", this::load));
        }
        assertFalse(cache.isOpen());
        assertEquals("value 3", cache.get("k", this::load));
    }

    @Test
    public void nestedOpenJoinsTheOuterRun() {
        try (UpdateRunCache.Scope outer = cache.open()) {
            cache.get("k", this::load);
            try (UpdateRunCache.Scope inner = cache.open()) {
                assertEquals("value 1", cache.get("k", this::load));
            }
            // Closing the inner scope doesn't end the run
            assertTrue(cache.isOpen());
            assertEquals("value 1", cache.get("k", this::load));
        }
        assertFalse(cache.isOpen());
    }

    @Test
    public void get_doesNotCacheFailures() {
        try (UpdateRunCache.Scope ignored = cache.open()) {
            assertThrows(IOException.class, () -> cache.get("k", () -> {
                loads.incrementAndGet();
                throw new IOException("down");
            }));
            assertEquals("value 2", cache.get("k", this::load));
        }
    }

    @Test
    public void getCachingFailures_rethrowsTheSameFailureForTheRun() throws Exception {
        IOException failure = new IOException("rate limited");
        try (UpdateRunCache.Scope ignored = cache.open()) {
            Exception first = assertThrows(IOException.class, () -> cache.getCachingFailures("k", () -> {
                loads.incrementAndGet();
                throw failure;
            }));
            Exception second = assertThrows(IOException.class, () -> cache.getCachingFailures("k", this::load));
            assertSame(failure, first);
            assertSame(failure, second);
            assertEquals(1, loads.get());
        }
        // A new run tries again
        assertEquals("value 2", cache.getCachingFailures("k", this::load));
    }

    @Test
    public void runsAreSeparatePerThread() throws Exception {
        try (UpdateRunCache.Scope ignored = cache.open()) {
            cache.get("k", this::load);
            java.util.concurrent.atomic.AtomicBoolean openOnOtherThread = new java.util.concurrent.atomic.AtomicBoolean(true);
            Thread other = new Thread(() -> openOnOtherThread.set(cache.isOpen()));
            other.start();
            other.join();
            assertFalse(openOnOtherThread.get());
        }
    }
}
