package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.responses.UpdatePlayersResponse;
import com.ko.footballupdater.services.PlayerService;
import com.ko.footballupdater.services.PlayerSyncService;
import com.ko.footballupdater.unit.utils.OpenEntityManagerRunnerTest;
import com.ko.footballupdater.utils.OpenEntityManagerRunner;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PlayerSyncServiceTest {

    private final PlayerService playerService = mock(PlayerService.class);
    private final PlayerSyncService playerSyncService = new PlayerSyncService(playerService,
            new OpenEntityManagerRunner(OpenEntityManagerRunnerTest.mockEntityManagerFactory()));

    private PlayerSyncService.SyncStatus awaitFinished() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            PlayerSyncService.SyncStatus status = playerSyncService.getStatus();
            if (status.state() != PlayerSyncService.State.RUNNING) {
                return status;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Sync did not finish");
    }

    @Test
    public void initialStatus_idle() {
        assertEquals(PlayerSyncService.State.IDLE, playerSyncService.getStatus().state());
    }

    @Test
    public void start_success_reportsPlayersUpdated() throws Exception {
        UpdatePlayersResponse response = new UpdatePlayersResponse();
        response.setNumPlayersUpdated(4);
        when(playerService.updateDataForAllPlayers()).thenReturn(response);

        assertTrue(playerSyncService.start());
        PlayerSyncService.SyncStatus status = awaitFinished();

        assertEquals(PlayerSyncService.State.DONE, status.state());
        assertEquals(4, status.playersUpdated());
        assertNotNull(status.startedAt());
        assertNotNull(status.finishedAt());
    }

    @Test
    public void start_runsWithEntityManagerBound() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean bound = new java.util.concurrent.atomic.AtomicBoolean();
        when(playerService.updateDataForAllPlayers()).thenAnswer(invocation -> {
            bound.set(org.springframework.transaction.support.TransactionSynchronizationManager.getResourceMap().size() == 1);
            return new UpdatePlayersResponse();
        });

        assertTrue(playerSyncService.start());
        assertEquals(PlayerSyncService.State.DONE, awaitFinished().state());
        assertTrue(bound.get(), "Lazy collections need an EntityManager bound to the background thread");
    }

    @Test
    public void start_failure_reportsError() throws Exception {
        when(playerService.updateDataForAllPlayers()).thenThrow(new IllegalStateException("A player data update is already running"));

        assertTrue(playerSyncService.start());
        PlayerSyncService.SyncStatus status = awaitFinished();

        assertEquals(PlayerSyncService.State.FAILED, status.state());
        assertEquals("A player data update is already running", status.error());
    }

    @Test
    public void start_whileRunning_doesNotStartAgain() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(playerService.updateDataForAllPlayers()).thenAnswer(invocation -> {
            release.await(5, TimeUnit.SECONDS);
            return new UpdatePlayersResponse();
        });

        assertTrue(playerSyncService.start());
        assertFalse(playerSyncService.start());
        assertEquals(PlayerSyncService.State.RUNNING, playerSyncService.getStatus().state());

        release.countDown();
        assertEquals(PlayerSyncService.State.DONE, awaitFinished().state());
        verify(playerService, times(1)).updateDataForAllPlayers();
    }
}
