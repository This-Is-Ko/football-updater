package com.ko.footballupdater.controllers.views;

import com.ko.footballupdater.models.form.PlayersDto;
import com.ko.footballupdater.responses.UpdatePlayersResponse;
import com.ko.footballupdater.services.PlayerService;
import com.ko.footballupdater.services.PlayerViewService;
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

@Slf4j
@Controller
@RequestMapping(path="/players")
public class PlayerViewController {

    @Autowired
    private PlayerViewService playerViewService;

    @Autowired
    private PlayerService playerService;

    /**
     * Display all players
     * @return players view
     */
    @GetMapping("")
    public String getPlayers(Model model) {
        PlayersDto playersDto = playerViewService.getPlayers();

        model.addAttribute("data", playersDto);
        return "players";
    }

    /**
     * Check the player's latest match now instead of waiting for the scheduled update. A new match creates a
     * draft as usual. With force, the latest match is parsed again even if it was already checked.
     */
    @PostMapping("/{playerId}/update")
    public String updatePlayer(@PathVariable("playerId") Integer playerId,
                               @RequestParam(value = "force", defaultValue = "false") boolean force,
                               RedirectAttributes redirectAttributes) {
        try {
            UpdatePlayersResponse response = playerService.updateDataForPlayer(playerId, force);
            if (response.getNumPlayersUpdated() > 0) {
                String name = response.getPlayersUpdated() != null && !response.getPlayersUpdated().isEmpty()
                        ? response.getPlayersUpdated().get(0).getName() : "Player " + playerId;
                addMessage(redirectAttributes, name + " updated: " + (force ? "latest match checked again" : "new match found")
                        + ", see Review Drafts", MessageType.SUCCESS);
            } else {
                addMessage(redirectAttributes, "Player " + playerId + ": no new match" + (force ? " data" : " since the last check"), MessageType.SUCCESS);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            addMessage(redirectAttributes, "Updating player " + playerId + " was interrupted", MessageType.ERROR);
        } catch (Exception ex) {
            log.atWarn().setMessage("Updating player from the players page failed").setCause(ex).addKeyValue("playerId", playerId).log();
            addMessage(redirectAttributes, "Updating player " + playerId + " failed - " + ex.getMessage(), MessageType.ERROR);
        }
        return "redirect:/players";
    }

    private void addMessage(RedirectAttributes redirectAttributes, String message, MessageType messageType) {
        redirectAttributes.addFlashAttribute("message", message);
        redirectAttributes.addFlashAttribute("messageType", messageType.getType());
    }
}
