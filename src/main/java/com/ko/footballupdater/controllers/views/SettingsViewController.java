package com.ko.footballupdater.controllers.views;

import com.ko.footballupdater.configuration.settings.SettingView;
import com.ko.footballupdater.configuration.settings.SettingsCatalog;
import com.ko.footballupdater.configuration.settings.SettingsService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.List;
import java.util.Map;

/**
 * Read-only view of the configured settings. Secrets show only whether they are set and their length.
 */
@Controller
@RequestMapping(path = "/settings")
public class SettingsViewController {

    private final SettingsService settingsService;

    public SettingsViewController(SettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping("")
    public String getSettings(Model model) {
        Map<String, List<SettingView>> groups = settingsService.getSettingsByGroup();
        List<SettingView> warnings = groups.values().stream().flatMap(List::stream)
                .filter(v -> v.status() == SettingView.Status.WARNING).toList();
        model.addAttribute("groups", groups);
        model.addAttribute("warnings", warnings);
        model.addAttribute("fixed", settingsService.getFixedSettings());
        model.addAttribute("stack", SettingsCatalog.STACK);
        return "settings";
    }
}
