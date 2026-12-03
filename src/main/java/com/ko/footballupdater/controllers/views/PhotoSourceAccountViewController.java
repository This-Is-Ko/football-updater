package com.ko.footballupdater.controllers.views;

import com.ko.footballupdater.configuration.PhotoProperties;
import com.ko.footballupdater.models.PhotoPermission;
import com.ko.footballupdater.models.Team;
import com.ko.footballupdater.repositories.TeamRepository;
import com.ko.footballupdater.services.PhotoSourceAccountService;
import com.ko.footballupdater.utils.MessageType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Instagram accounts the INSTAGRAM_FEED photo source reads.
 */
@Slf4j
@Controller
@RequestMapping(path = "/photo-accounts")
public class PhotoSourceAccountViewController {

    @Autowired
    private PhotoSourceAccountService accountService;

    @Autowired
    private TeamRepository teamRepository;

    @Autowired
    private PhotoProperties photoProperties;

    @GetMapping("")
    public String getAccounts(Model model) {
        List<Team> teams = new ArrayList<>();
        teamRepository.findAll().forEach(teams::add);
        teams.sort(Comparator.comparing(Team::getName, String.CASE_INSENSITIVE_ORDER));
        Map<Integer, String> teamNames = new HashMap<>();
        teams.forEach(team -> teamNames.put(team.getId(), team.getName()));
        model.addAttribute("accounts", accountService.getAccounts());
        model.addAttribute("teams", teams);
        model.addAttribute("teamNames", teamNames);
        model.addAttribute("permissions", PhotoPermission.values());
        model.addAttribute("hashtags", photoProperties.getInstagram().getHashtags().stream().filter(h -> h != null && !h.isBlank()).toList());
        model.addAttribute("sourceEnabled", photoProperties.getSources().stream().anyMatch(s -> s.trim().equalsIgnoreCase("INSTAGRAM_FEED")));
        return "photoAccounts";
    }

    @PostMapping("")
    public String addAccount(@RequestParam("username") String username, @RequestParam("permission") PhotoPermission permission,
                             @RequestParam(value = "teamId", required = false) Integer teamId,
                             @RequestParam(value = "note", required = false) String note,
                             RedirectAttributes redirectAttributes) {
        try {
            accountService.addAccount(username, permission, teamId, note);
            addMessage(redirectAttributes, "Account added", MessageType.SUCCESS);
        } catch (Exception ex) {
            addMessage(redirectAttributes, "Adding account failed - " + ex.getMessage(), MessageType.ERROR);
        }
        return "redirect:/photo-accounts";
    }

    @PostMapping("/{id}")
    public String updateAccount(@PathVariable("id") Long id, @RequestParam("permission") PhotoPermission permission,
                                @RequestParam(value = "enabled", defaultValue = "false") boolean enabled,
                                RedirectAttributes redirectAttributes) {
        try {
            accountService.updateAccount(id, permission, enabled);
            addMessage(redirectAttributes, "Account updated", MessageType.SUCCESS);
        } catch (Exception ex) {
            addMessage(redirectAttributes, "Updating account failed - " + ex.getMessage(), MessageType.ERROR);
        }
        return "redirect:/photo-accounts";
    }

    @PostMapping("/{id}/delete")
    public String deleteAccount(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        try {
            accountService.deleteAccount(id);
            addMessage(redirectAttributes, "Account removed", MessageType.SUCCESS);
        } catch (Exception ex) {
            addMessage(redirectAttributes, "Removing account failed - " + ex.getMessage(), MessageType.ERROR);
        }
        return "redirect:/photo-accounts";
    }

    private void addMessage(RedirectAttributes redirectAttributes, String message, MessageType messageType) {
        redirectAttributes.addFlashAttribute("message", message);
        redirectAttributes.addFlashAttribute("messageType", messageType.getType());
    }
}
