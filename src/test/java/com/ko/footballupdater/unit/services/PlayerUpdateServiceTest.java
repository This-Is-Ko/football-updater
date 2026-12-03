package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.responses.UpdatePlayersResponse;
import com.ko.footballupdater.services.PlayerService;
import com.ko.footballupdater.services.PlayerUpdateService;
import com.ko.footballupdater.services.PlayerUpdateService.State;
import com.ko.footballupdater.utils.OpenEntityManagerRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PlayerUpdateServiceTest {

    private PlayerService playerService;
    private PlayerUpdateService service;

    @BeforeEach
    public void setup() throws Exception {
        playerService = mock(PlayerService.class);
        OpenEntityManagerRunner runner = mock(OpenEntityManagerRunner.class);
        // Run the work directly, without a real EntityManager
        when(runner.run(any())).thenAnswer(invocation -> ((OpenEntityManagerRunner.Work<?>) invocation.getArgument(0)).run());
        service = new PlayerUpdateService(playerService, runner);
    }

    private PlayerUpdateService.UpdateStatus waitUntilFinished(int playerId) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            PlayerUpdateService.UpdateStatus status = service.getStatus(playerId);
            if (status != null && !status.active()) {
                return status;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Update didn't finish: " + service.getStatus(playerId));
    }

    private static UpdatePlayersResponse response(int updated) {
        UpdatePlayersResponse response = new UpdatePlayersResponse();
        response.setNumPlayersUpdated(updated);
        return response;
    }

    @Test
    public void start_runsInBackgroundAndRecordsResult() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(playerService.updateDataForPlayer(16, true)).thenAnswer(invocation -> {
            release.await(5, TimeUnit.SECONDS);
            return response(1);
        });

        assertTrue(service.start(16, true));
        // start returns before the update finishes
        assertTrue(service.getStatus(16).active());
        release.countDown();

        PlayerUpdateService.UpdateStatus status = waitUntilFinished(16);
        assertEquals(State.DONE, status.state());
        assertEquals(1, status.playersUpdated());
        assertTrue(status.force());
        assertTrue(status.finishedAt() != null);
    }

    @Test
    public void start_samePlayerWhileActive_notStartedTwice() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(playerService.updateDataForPlayer(16, false)).thenAnswer(invocation -> {
            release.await(5, TimeUnit.SECONDS);
            return response(0);
        });

        assertTrue(service.start(16, false));
        assertFalse(service.start(16, false));
        release.countDown();
        assertEquals(0, waitUntilFinished(16).playersUpdated());

        // Can run again once finished
        assertTrue(service.start(16, false));
        waitUntilFinished(16);
        verify(playerService, times(2)).updateDataForPlayer(16, false);
    }

    @Test
    public void start_failure_recordedWithMessage() throws Exception {
        when(playerService.updateDataForPlayer(99, false)).thenThrow(new RuntimeException("Player name not found"));

        assertTrue(service.start(99, false));

        PlayerUpdateService.UpdateStatus status = waitUntilFinished(99);
        assertEquals(State.FAILED, status.state());
        assertEquals("Player name not found", status.error());
    }

    @Test
    public void getStatuses_keyedByPlayer() throws Exception {
        when(playerService.updateDataForPlayer(16, false)).thenReturn(response(1));
        when(playerService.updateDataForPlayer(17, false)).thenReturn(response(0));

        service.start(16, false);
        service.start(17, false);
        waitUntilFinished(16);
        waitUntilFinished(17);

        assertEquals(2, service.getStatuses().size());
        assertEquals(State.DONE, service.getStatuses().get(17).state());
    }
}
