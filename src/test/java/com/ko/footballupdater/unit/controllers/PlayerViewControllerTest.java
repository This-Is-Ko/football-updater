package com.ko.footballupdater.unit.controllers;

import com.ko.footballupdater.controllers.views.PlayerViewController;
import com.ko.footballupdater.interceptors.SecurityConfig;
import com.ko.footballupdater.models.CheckedStatus;
import com.ko.footballupdater.models.DataSourceSiteName;
import com.ko.footballupdater.models.Player;
import com.ko.footballupdater.models.form.PlayersDto;
import com.ko.footballupdater.responses.UpdatePlayersResponse;
import com.ko.footballupdater.services.PlayerService;
import com.ko.footballupdater.services.PlayerViewService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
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
    private PlayerService playerService;

    private static UpdatePlayersResponse updated(String name) {
        UpdatePlayersResponse response = new UpdatePlayersResponse();
        response.setPlayersUpdated(List.of(new Player(name)));
        response.setNumPlayersUpdated(1);
        return response;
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
                .andExpect(content().string(containsString("action=\"/players/16/update\"")))
                .andExpect(content().string(containsString("Update now")))
                .andExpect(content().string(containsString("name=\"force\" value=\"true\"")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
    }

    @Test
    @WithMockUser
    public void updatePlayer_newMatch_updatesAndRedirectsWithMessage() throws Exception {
        when(playerService.updateDataForPlayer(16, false)).thenReturn(updated("Amy Sayer"));

        mockMvc.perform(post("/players/16/update").with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/players"))
                .andExpect(flash().attribute("message", "Amy Sayer updated: new match found, see Review Drafts"))
                .andExpect(flash().attribute("messageType", "success"));
        verify(playerService).updateDataForPlayer(16, false);
    }

    @Test
    @WithMockUser
    public void updatePlayer_force_passedThrough() throws Exception {
        when(playerService.updateDataForPlayer(16, true)).thenReturn(updated("Amy Sayer"));

        mockMvc.perform(post("/players/16/update").param("force", "true").with(csrf()))
                .andExpect(flash().attribute("message", "Amy Sayer updated: latest match checked again, see Review Drafts"));
        verify(playerService).updateDataForPlayer(16, true);
    }

    @Test
    @WithMockUser
    public void updatePlayer_noNewMatch_saysSo() throws Exception {
        when(playerService.updateDataForPlayer(16, false)).thenReturn(new UpdatePlayersResponse());

        mockMvc.perform(post("/players/16/update").with(csrf()))
                .andExpect(flash().attribute("message", "Player 16: no new match since the last check"));
    }

    @Test
    @WithMockUser
    public void updatePlayer_failure_showsError() throws Exception {
        when(playerService.updateDataForPlayer(99, false)).thenThrow(new RuntimeException("Player name not found"));

        mockMvc.perform(post("/players/99/update").with(csrf()))
                .andExpect(redirectedUrl("/players"))
                .andExpect(flash().attribute("message", "Updating player 99 failed - Player name not found"))
                .andExpect(flash().attribute("messageType", "error"));
    }

    @Test
    public void updatePlayer_notSignedIn_rejected() throws Exception {
        mockMvc.perform(post("/players/16/update").with(csrf()))
                .andExpect(status().is4xxClientError());
        verify(playerService, never()).updateDataForPlayer(anyInt(), anyBoolean());
    }

    @Test
    @WithMockUser
    public void updatePlayer_withoutCsrfToken_rejected() throws Exception {
        mockMvc.perform(post("/players/16/update"))
                .andExpect(status().isForbidden());
        verify(playerService, never()).updateDataForPlayer(anyInt(), anyBoolean());
    }
}
