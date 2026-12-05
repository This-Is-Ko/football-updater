package com.ko.footballupdater.services;

import com.amazonaws.services.kms.model.NotFoundException;
import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.configuration.InstagramPostProperies;
import com.ko.footballupdater.models.AlternativePlayerName;
import com.ko.footballupdater.models.CheckedStatus;
import com.ko.footballupdater.models.DataSource;
import com.ko.footballupdater.models.DataSourceSiteName;
import com.ko.footballupdater.models.DataSourceType;
import com.ko.footballupdater.models.Player;
import com.ko.footballupdater.models.PlayerMatchPerformanceStats;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.PostType;
import com.ko.footballupdater.repositories.PlayerRepository;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.request.RequestDataSource;
import com.ko.footballupdater.request.UpdatePlayerRequest;
import com.ko.footballupdater.responses.UpdatePlayersResponse;
import com.ko.footballupdater.utils.PostHelper;
import com.ko.footballupdater.utils.UpdateRunCache;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

@Slf4j
@Service
public class PlayerService {

    private final AtomicBoolean allPlayersUpdateRunning = new AtomicBoolean(false);

    @Autowired
    private PlayerRepository playerRepository;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private ParsingService parsingService;

    @Autowired
    private EmailService emailService;

    @Autowired
    private DiscordNotificationService discordNotificationService;

    @Autowired
    private AmazonS3Service amazonS3Service;

    @Autowired
    private PostHelper postHelper;

    @Autowired
    private ImageGeneratorService imageGeneratorService;

    @Autowired
    private UpdateRunCache runCache;

    @Autowired
    private InstagramPostProperies instagramPostProperies;

    @Autowired
    private ImageGeneratorProperties imageGeneratorProperties;

    @Autowired
    private PostDraftService postDraftService;

    public Player addPlayer(Player newPlayer, DataSourceSiteName dataSourceSiteName) throws IllegalArgumentException {
        if (!playerRepository.findByNameEquals(newPlayer.getName()).isEmpty()) {
            throw new IllegalArgumentException("Player already exists");
        }

        newPlayer.setCheckedStatus(new CheckedStatus(dataSourceSiteName));
        return playerRepository.save(newPlayer);
    }

    public Player addPlayer(Player newPlayer) throws IllegalArgumentException {
        // Default to FOTMOB
        return addPlayer(newPlayer, DataSourceSiteName.FOTMOB);
    }

    public Player updatePlayer(Integer playerId, UpdatePlayerRequest updatePlayerRequest) throws IllegalArgumentException {
        // Find player
        Optional<Player> playerSearchResult = playerRepository.findById(playerId);
        if (playerSearchResult.isEmpty()) {
            throw new NotFoundException("Player can't be found");
        }
        Player player = playerSearchResult.get();

        if (updatePlayerRequest.getDataSources() != null && !updatePlayerRequest.getDataSources().isEmpty()) {
            Set<DataSource> dataSources = player.getDataSources() != null && !player.getDataSources().isEmpty() ? player.getDataSources() : new HashSet<>();
            for (RequestDataSource requestDataSource : updatePlayerRequest.getDataSources()) {
                dataSources.add(new DataSource(DataSourceType.PLAYER, requestDataSource.getSiteName(), requestDataSource.getUrl()));
            }
            player.setDataSources(dataSources);
        }
        if (updatePlayerRequest.getAlternativeNames() != null) {
            Set<AlternativePlayerName> alternativePlayerNames = player.getAlternativeNames() != null && !player.getAlternativeNames().isEmpty() ? player.getAlternativeNames() : new HashSet<>();
            Set<AlternativePlayerName> newAlternativeNames = updatePlayerRequest.getAlternativeNames().stream()
                    .filter(name -> !name.isEmpty())
                    .map(AlternativePlayerName::new)
                    .collect(Collectors.toSet());
            alternativePlayerNames.addAll(newAlternativeNames);
            player.setAlternativeNames(alternativePlayerNames);
        }
        if (updatePlayerRequest.getShirtNumber() != null) {
            if (updatePlayerRequest.getShirtNumber() < 0 || updatePlayerRequest.getShirtNumber() > 99) {
                throw new IllegalArgumentException("Shirt number must be 0 to 99");
            }
            player.setShirtNumber(updatePlayerRequest.getShirtNumber());
        }
        Player updatedPlayer = playerRepository.save(player);
        log.info("Updated player" + updatedPlayer.getName());
        return updatedPlayer;
    }

    public Iterable<Player> getPlayers() {
        return playerRepository.findAll();
    }

    public UpdatePlayersResponse updateDataForAllPlayers() throws InterruptedException {
        // Only one full update at a time, e.g. the scheduled run and a manual trigger overlapping
        if (!allPlayersUpdateRunning.compareAndSet(false, true)) {
            throw new IllegalStateException("A player data update is already running");
        }
        try {
            // Find latest match data for each player
            Iterator<Player> playerIterator = playerRepository.findAll().iterator();
            List<Player> requestPlayersToUpdate = new ArrayList<>();

            while(playerIterator.hasNext()){
                Player player = playerIterator.next();
                requestPlayersToUpdate.add(player);
            }

            return updateDataForPlayers(requestPlayersToUpdate);
        } finally {
            allPlayersUpdateRunning.set(false);
        }
    }

    public UpdatePlayersResponse updateDataForPlayer(Integer playerId) throws NotFoundException, InterruptedException {
        return updateDataForPlayer(playerId, false);
    }

    /**
     * @param force re-parse the player's latest match even if it was already checked
     */
    public UpdatePlayersResponse updateDataForPlayer(Integer playerId, boolean force) throws NotFoundException, InterruptedException {
        // Find latest match data for individual player
        Optional<Player> requestPlayersToUpdate = playerRepository.findById(playerId);
        if (requestPlayersToUpdate.isEmpty()) {
            throw new NotFoundException("Player name not found");
        }
        return updateDataForPlayers(force, requestPlayersToUpdate.stream().toList());
    }

    public UpdatePlayersResponse updateDataForPlayers(List<Player> requestPlayersToUpdate) throws InterruptedException {
        return updateDataForPlayers(false, requestPlayersToUpdate);
    }

    public UpdatePlayersResponse updateDataForPlayers(boolean force, List<Player> requestPlayersToUpdate) throws InterruptedException {
        // One run: pages and Instagram posts shared by several players (same match) are fetched once
        try (UpdateRunCache.Scope ignored = runCache.open()) {
            return updateDataForPlayersInRun(force, requestPlayersToUpdate);
        }
    }

    private UpdatePlayersResponse updateDataForPlayersInRun(boolean force, List<Player> requestPlayersToUpdate) throws InterruptedException {
        UpdatePlayersResponse response = new UpdatePlayersResponse();

        // Find latest match data for each player
        List<Post> posts = new ArrayList<>();

        for (Player player : requestPlayersToUpdate) {
            PlayerMatchPerformanceStats playerMatchPerformanceStats = force
                    ? parsingService.parsePlayerMatchData(player, true)
                    : parsingService.parsePlayerMatchData(player);
            if (playerMatchPerformanceStats == null) {
                // No new updates
                continue;
            }
            // Generate post and caption
            Post post = new Post(PostType.ALL_STAT_POST, player, playerMatchPerformanceStats);
            try {
                if (imageGeneratorProperties.isEnabled()) {
                    // Generate stat images
                    imageGeneratorService.generatePlayerStatImage(post);
                    // Upload stat images to s3
                    amazonS3Service.uploadToS3(post);
                }
                // Generate any additional team hashtags
                String hashtags = "";
                if (post.getPlayerMatchPerformanceStats().getMatch().getRelevantTeam() != null && !post.getPlayerMatchPerformanceStats().getMatch().getRelevantTeam().isEmpty()) {
                    hashtags = postHelper.generateTeamHashtags(post.getPlayerMatchPerformanceStats().getMatch().getRelevantTeam());
                    log.atInfo().setMessage("Set team hashtags to: " + hashtags).addKeyValue("player", player.getName()).log();
                } else {
                    log.atWarn().setMessage("Unable to generate team hashtags due to relevant team missing").addKeyValue("player", player.getName()).log();
                }
                // Generate caption
                postHelper.generatePostCaption(instagramPostProperies.getVersion(), post, instagramPostProperies.getDefaultHashtags() + hashtags);
                log.atInfo().setMessage("Generated post caption: " + post.getCaption()).addKeyValue("player", player.getName()).log();
                // Generate image search links
                postHelper.generatePostImageSearchUrl(post);
            } catch (Exception e) {
                // Skip if image generation or upload fails, allows future retry
                log.atWarn().setMessage("Unable to generate or upload image").addKeyValue("player", player.getName()).log();
                continue;
            }
            posts.add(post);
        }
        log.atInfo().setMessage("Updating all players completed").log();

        // No updates
        if (posts.isEmpty()) {
            log.atInfo().setMessage("No posts created").log();
            return response;
        }

        // Save new posts so they have ids, then prepare them as drafts for the approval queue
        for (int i = 0; i < posts.size(); i++) {
            Post saved = postRepository.save(posts.get(i));
            if (saved != null && saved.getId() != null) {
                // Keep transient fields (image file names, search urls) from the in-memory post
                posts.get(i).setId(saved.getId());
            }
        }
        List<Post> summaryDrafts = new ArrayList<>();
        try {
            List<Post> built = postDraftService.processNewPosts(posts);
            if (built != null) {
                summaryDrafts.addAll(built);
            }
        } catch (Exception ex) {
            log.atWarn().setMessage("Preparing drafts failed, posts keep their template captions").setCause(ex).log();
        }
        List<Post> postsToNotify = new ArrayList<>(posts);
        postsToNotify.addAll(summaryDrafts);

        // Notify Discord first: it issues the review links, which are saved with the posts below
        response.setDiscordSent(discordNotificationService.sendNewPosts(postsToNotify));

        // Attempt to send email with updates
        boolean isEmailSent = emailService.sendEmailUpdate(postsToNotify);
        // Save the review link nonces issued for summary drafts
        for (Post summaryDraft : summaryDrafts) {
            postRepository.save(summaryDraft);
        }

        response.setEmailSent(isEmailSent);
        // Update player checked status regardless of email status
        List<Player> playersToUpdate = new ArrayList<>();
        Date currentDateTime = new Date();
        for (Post post : posts) {
            // Save post in database for dashboard use
            postRepository.save(post);

            post.getPlayer().getCheckedStatus().setLastChecked(currentDateTime);
            post.getPlayer().getCheckedStatus().setLatestCheckedMatchUrl(post.getPlayerMatchPerformanceStats().getMatch().getUrl());
            post.getPlayer().getCheckedStatus().setLatestCheckedMatchDate(post.getPlayerMatchPerformanceStats().getMatch().getDate());
            playersToUpdate.add(post.getPlayer());
        }
        playerRepository.saveAll(playersToUpdate);
        log.atInfo().setMessage("Updated player entries with latest data").log();

        // Populate response
        response.setPlayersUpdated(playersToUpdate);
        response.setNumPlayersUpdated(playersToUpdate.size());
        return response;
    }
}
