package com.ko.footballupdater.unit.controllers;

import com.ko.footballupdater.configuration.settings.SettingsService;
import com.ko.footballupdater.controllers.views.SettingsViewController;
import com.ko.footballupdater.interceptors.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Renders the page with the real SettingsService over the test environment, so the secret check covers the
 * whole path from the environment to the HTML.
 */
@WebMvcTest(controllers = SettingsViewController.class)
@Import({SecurityConfig.class, SettingsService.class})
@TestPropertySource(properties = {
        "dashboard.password=test-dashboard-password-value",
        "DISCORD_WEBHOOK_URL=https://discord.com/api/webhooks/123/secret-token-value",
        "IG_POST_ACCOUNT_NAME=matildas_updates"})
public class SettingsViewControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    public void settings_requiresLogin() throws Exception {
        mockMvc.perform(get("/settings").accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/login"));
    }

    @Test
    @WithMockUser
    public void settings_showsValuesAndHidesSecrets() throws Exception {
        mockMvc.perform(get("/settings"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("DASHBOARD_PASSWORD")))
                .andExpect(content().string(containsString("Set, 29 chars")))
                .andExpect(content().string(containsString("matildas_updates")))
                .andExpect(content().string(containsString("Fixed in code")))
                .andExpect(content().string(not(containsString("test-dashboard-password-value"))))
                .andExpect(content().string(not(containsString("secret-token-value"))));
    }
}
