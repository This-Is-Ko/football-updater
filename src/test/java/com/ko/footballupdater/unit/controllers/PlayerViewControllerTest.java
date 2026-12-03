package com.ko.footballupdater.unit.controllers;

import com.ko.footballupdater.controllers.views.PlayerViewController;
import com.ko.footballupdater.interceptors.SecurityConfig;
import com.ko.footballupdater.models.CheckedStatus;
import com.ko.footballupdater.models.DataSourceSiteName;
import com.ko.footballupdater.models.Player;
import com.ko.footballupdater.models.form.PlayersDto;
import com.ko.footballupdater.services.PlayerUpdateService;
import com.ko.footballupdater.services.PlayerUpdateService.State;
import com.ko.footballupdater.services.PlayerUpdateService.UpdateStatus;
import com.ko.footballupdater.services.PlayerViewService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = PlayerViewController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = {"dashboard.password=test-password"})
public class PlayerViewControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private PlayerViewService playerViewService;

    @MockBean
    private PlayerUpdateService playerUpdateService;

    private static UpdateStatus queued(int playerId, boolean force) {
        return new UpdateStatus(playerId, State.QUEUED, force, Instant.parse("2026-12-03T07:40:00Z"), null, null, null);
    }

    @Test
    @WithMockUser
    public void getPlayers_eachRowHasUpdateButtons() throws Exception {
        Player player = new Player("Amy Sayer");
        player.setId(16);
        player.setCheckedStatus(new CheckedStatus(DataSourceSiteName.SOFASCORE));
        PlayersDto dto = new PlayersDto();
        dto.setPlayers(List.of(player));
        when(playerViewService.getPlayers()).thenReturn(dto);

        mockMvc.perform(get("/players"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-update-url=\"/players/16/update\"")))
                .andExpect(content().string(containsString("data-update-url=\"/players/16/update?force=true\"")))
                .andExpect(content().string(containsString("Update now")))
                .andExpect(content().string(containsString("data-csrf-token=")))
                .andExpect(content().string(containsString("data-status-url=\"/players/update-status\"")));
    }

    @Test
    @WithMockUser
    public void updatePlayer_started_returnsAcceptedWithoutWaiting() throws Exception {
        when(playerUpdateService.start(16, false)).thenReturn(true);
        when(playerUpdateService.getStatus(16)).thenReturn(queued(16, false));

        mockMvc.perform(post("/players/16/update").with(csrf()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.playerId").value(16))
                .andExpect(jsonPath("$.state").value("QUEUED"))
                .andExpect(jsonPath("$.force").value(false));
        verify(playerUpdateService).start(16, false);
    }

    @Test
    @WithMockUser
    public void updatePlayer_force_passedThrough() throws Exception {
        when(playerUpdateService.start(16, true)).thenReturn(true);
        when(playerUpdateService.getStatus(16)).thenReturn(queued(16, true));

        mockMvc.perform(post("/players/16/update").param("force", "true").with(csrf()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.force").value(true));
        verify(playerUpdateService).start(16, true);
    }

    @Test
    @WithMockUser
    public void updatePlayer_alreadyRunning_conflict() throws Exception {
        when(playerUpdateService.start(16, false)).thenReturn(false);
        when(playerUpdateService.getStatus(16)).thenReturn(new UpdateStatus(16, State.RUNNING, false, Instant.now(), null, null, null));

        mockMvc.perform(post("/players/16/update").with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.state").value("RUNNING"));
    }

    @Test
    @WithMockUser
    public void updateStatuses_keyedByPlayerId() throws Exception {
        when(playerUpdateService.getStatuses()).thenReturn(Map.of(16,
                new UpdateStatus(16, State.DONE, false, Instant.now(), Instant.now(), 1, null)));

        mockMvc.perform(get("/players/update-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['16'].state").value("DONE"))
                .andExpect(jsonPath("$['16'].playersUpdated").value(1));
    }

    @Test
    public void updatePlayer_notSignedIn_rejected() throws Exception {
        mockMvc.perform(post("/players/16/update").with(csrf()))
                .andExpect(status().is4xxClientError());
        verify(playerUpdateService, never()).start(anyInt(), anyBoolean());
    }

    @Test
    @WithMockUser
    public void updatePlayer_withoutCsrfToken_rejected() throws Exception {
        mockMvc.perform(post("/players/16/update"))
                .andExpect(status().isForbidden());
        verify(playerUpdateService, never()).start(anyInt(), anyBoolean());
    }
}
