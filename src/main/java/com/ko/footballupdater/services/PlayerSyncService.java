package com.ko.footballupdater.services;

import com.ko.footballupdater.responses.UpdatePlayersResponse;
import com.ko.footballupdater.utils.OpenEntityManagerRunner;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs the all-players data update in the background for the dashboard sync button,
 * so the browser request returns straight away and the page polls {@link #getStatus()}.
 */
@Slf4j
@Service
public class PlayerSyncService {

    public enum State { IDLE, RUNNING, DONE, FAILED }

    public record SyncStatus(State state, Instant startedAt, Instant finishedAt, Integer playersUpdated, String error) {
        static SyncStatus idle() {
            return new SyncStatus(State.IDLE, null, null, null, null);
        }
    }

    private final PlayerService playerService;

    private final OpenEntityManagerRunner openEntityManagerRunner;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "dashboard-player-sync");
        thread.setDaemon(true);
        return thread;
    });

    private volatile SyncStatus status = SyncStatus.idle();

    public PlayerSyncService(PlayerService playerService, OpenEntityManagerRunner openEntityManagerRunner) {
        this.playerService = playerService;
        this.openEntityManagerRunner = openEntityManagerRunner;
    }

    /**
     * Start a sync unless one started from the dashboard is already running.
     * @return true if a new sync was started
     */
    public synchronized boolean start() {
        if (status.state() == State.RUNNING) {
            return false;
        }
        Instant startedAt = Instant.now();
        status = new SyncStatus(State.RUNNING, startedAt, null, null, null);
        executor.submit(() -> run(startedAt));
        return true;
    }

    public SyncStatus getStatus() {
        return status;
    }

    private void run(Instant startedAt) {
        log.atInfo().setMessage("Dashboard player sync started").log();
        try {
            UpdatePlayersResponse response = openEntityManagerRunner.run(playerService::updateDataForAllPlayers);
            int updated = response != null ? response.getNumPlayersUpdated() : 0;
            status = new SyncStatus(State.DONE, startedAt, Instant.now(), updated, null);
            log.atInfo().setMessage("Dashboard player sync completed - players updated: " + updated).log();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            status = new SyncStatus(State.FAILED, startedAt, Instant.now(), null, "Interrupted");
            log.atError().setMessage("Dashboard player sync interrupted").setCause(ex).log();
        } catch (Exception ex) {
            String message = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            status = new SyncStatus(State.FAILED, startedAt, Instant.now(), null, message);
            log.atError().setMessage("Dashboard player sync failed").setCause(ex).log();
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
