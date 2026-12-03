package com.ko.footballupdater.services;

import com.ko.footballupdater.responses.UpdatePlayersResponse;
import com.ko.footballupdater.utils.OpenEntityManagerRunner;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs single-player data updates from the Players page in the background, so the browser request returns straight
 * away and the page polls {@link #getStatuses()}. Updates run one at a time, in the order they were started.
 */
@Slf4j
@Service
public class PlayerUpdateService {

    public enum State { QUEUED, RUNNING, DONE, FAILED }

    /**
     * @param playersUpdated 1 when a new match was found (or re-parsed with force), 0 when there was nothing new
     */
    public record UpdateStatus(int playerId, State state, boolean force, Instant startedAt, Instant finishedAt,
                               Integer playersUpdated, String error) {

        public boolean active() {
            return state == State.QUEUED || state == State.RUNNING;
        }
    }

    private final PlayerService playerService;

    private final OpenEntityManagerRunner openEntityManagerRunner;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "players-page-update");
        thread.setDaemon(true);
        return thread;
    });

    private final Map<Integer, UpdateStatus> statuses = new ConcurrentHashMap<>();

    public PlayerUpdateService(PlayerService playerService, OpenEntityManagerRunner openEntityManagerRunner) {
        this.playerService = playerService;
        this.openEntityManagerRunner = openEntityManagerRunner;
    }

    /**
     * Queue an update for the player unless one is already queued or running for them.
     * @return true if a new update was queued
     */
    public synchronized boolean start(int playerId, boolean force) {
        UpdateStatus current = statuses.get(playerId);
        if (current != null && current.active()) {
            return false;
        }
        statuses.put(playerId, new UpdateStatus(playerId, State.QUEUED, force, Instant.now(), null, null, null));
        executor.submit(() -> run(playerId, force));
        return true;
    }

    public UpdateStatus getStatus(int playerId) {
        return statuses.get(playerId);
    }

    /**
     * Latest update started from the Players page for each player, since the app started.
     */
    public Map<Integer, UpdateStatus> getStatuses() {
        return Map.copyOf(statuses);
    }

    void run(int playerId, boolean force) {
        Instant startedAt = Instant.now();
        statuses.put(playerId, new UpdateStatus(playerId, State.RUNNING, force, startedAt, null, null, null));
        log.atInfo().setMessage("Players page update started").addKeyValue("playerId", playerId).addKeyValue("force", force).log();
        try {
            UpdatePlayersResponse response = openEntityManagerRunner.run(() -> playerService.updateDataForPlayer(playerId, force));
            int updated = response != null ? response.getNumPlayersUpdated() : 0;
            statuses.put(playerId, new UpdateStatus(playerId, State.DONE, force, startedAt, Instant.now(), updated, null));
            log.atInfo().setMessage("Players page update completed - players updated: " + updated).addKeyValue("playerId", playerId).log();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            statuses.put(playerId, new UpdateStatus(playerId, State.FAILED, force, startedAt, Instant.now(), null, "Interrupted"));
            log.atError().setMessage("Players page update interrupted").setCause(ex).addKeyValue("playerId", playerId).log();
        } catch (Exception ex) {
            String message = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            statuses.put(playerId, new UpdateStatus(playerId, State.FAILED, force, startedAt, Instant.now(), null, message));
            log.atError().setMessage("Players page update failed").setCause(ex).addKeyValue("playerId", playerId).log();
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
