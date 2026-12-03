package com.ko.footballupdater.controllers.views;

import com.ko.footballupdater.models.form.PlayersDto;
import com.ko.footballupdater.services.PlayerUpdateService;
import com.ko.footballupdater.services.PlayerViewService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.Map;

@Slf4j
@Controller
@RequestMapping(path="/players")
public class PlayerViewController {

    @Autowired
    private PlayerViewService playerViewService;

    @Autowired
    private PlayerUpdateService playerUpdateService;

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
     * Start checking the player's latest match in the background instead of waiting for the scheduled update.
     * A new match creates a draft as usual. With force, the latest match is parsed again even if it was already checked.
     * @return the player's update status, 202 if started or 409 if an update for them is already queued or running
     */
    @PostMapping("/{playerId}/update")
    @ResponseBody
    public ResponseEntity<PlayerUpdateService.UpdateStatus> updatePlayer(@PathVariable("playerId") Integer playerId,
                                                                         @RequestParam(value = "force", defaultValue = "false") boolean force) {
        boolean started = playerUpdateService.start(playerId, force);
        return ResponseEntity.status(started ? HttpStatus.ACCEPTED : HttpStatus.CONFLICT).body(playerUpdateService.getStatus(playerId));
    }

    /**
     * Latest Players page update for each player, keyed by player id
     */
    @GetMapping("/update-status")
    @ResponseBody
    public Map<Integer, PlayerUpdateService.UpdateStatus> updateStatuses() {
        return playerUpdateService.getStatuses();
    }
}
