package com.ko.footballupdater.photo;

import com.ko.footballupdater.configuration.PhotoProperties;
import com.ko.footballupdater.models.AlternativePlayerName;
import com.ko.footballupdater.models.Match;
import com.ko.footballupdater.models.PhotoPermission;
import com.ko.footballupdater.models.PhotoSourceAccount;
import com.ko.footballupdater.models.Player;
import com.ko.footballupdater.repositories.PhotoSourceAccountRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Match photos from Instagram: club, league and national team accounts, photographers, and optionally hashtags
 * for fan photos. Accounts are managed on the Photo Accounts page, each with a permission level.
 * <p>
 * Candidates are ordered so the matcher tries the best first: accounts that don't need asking, then posts whose
 * caption names the player, then carousel slides 2 onwards before cover photos, then newest first.
 * The matcher (FACE_SIDECAR) decides which photo actually shows the player.
 */
@Slf4j
@Component
public class InstagramFeedPhotoSource implements PhotoSource {

    public static final String NAME = "INSTAGRAM_FEED";

    // Match dates are stored without a time, so allow for time zones and evening kick-offs
    private static final Duration WINDOW_START_SLACK = Duration.ofHours(14);

    @Autowired
    private PhotoSourceAccountRepository accountRepository;

    @Autowired
    private InstagramGraphClient graphClient;

    @Autowired
    private PhotoProperties photoProperties;

    record Ranked(PhotoCandidate candidate, int permissionRank, boolean mentionsPlayer, boolean coverPhoto) {
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<PhotoCandidate> findCandidates(Player player, Match match) {
        return findCandidates(player, match, new ArrayList<>());
    }

    @Override
    public List<PhotoCandidate> findCandidates(Player player, Match match, List<String> notes) {
        PhotoProperties.Instagram settings = photoProperties.getInstagram();
        Instant[] window = window(match, settings.getWindowDays());
        Set<String> names = playerNames(player);
        Integer teamId = player.getTeam() != null ? player.getTeam().getId() : null;

        List<Ranked> ranked = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>();
        List<PhotoSourceAccount> accounts = accountRepository.findByEnabledTrue();
        int otherTeamAccounts = 0;
        for (PhotoSourceAccount account : accounts) {
            if (account.getTeamId() != null && !account.getTeamId().equals(teamId)) {
                otherTeamAccounts++;
                continue;
            }
            try {
                List<InstagramGraphClient.IgPost> posts = graphClient.accountPosts(account.getUsername(), settings.getPostsPerAccount());
                int[] added = addPosts(ranked, seenUrls, posts, account.getPermission(), account.getUsername(), window, names);
                notes.add("@" + account.getUsername() + ": " + posts.size() + " recent posts, " + added[0] + " from the match window, "
                        + added[1] + " photos");
            } catch (Exception ex) {
                log.atWarn().setMessage("Unable to read Instagram account @" + account.getUsername() + ": " + ex.getMessage()).log();
                notes.add("@" + account.getUsername() + ": unable to read (" + ex.getMessage() + ")");
            }
        }
        if (accounts.isEmpty()) {
            notes.add("No enabled accounts on the Photo Accounts page");
        } else if (otherTeamAccounts > 0) {
            notes.add(otherTeamAccounts + " account(s) skipped, linked to another team");
        }
        for (String hashtag : settings.getHashtags()) {
            if (hashtag == null || hashtag.isBlank()) {
                continue;
            }
            try {
                List<InstagramGraphClient.IgPost> posts = graphClient.hashtagPosts(hashtag, 50);
                // The owner isn't returned for hashtag posts, so the reviewer finds them from the post link
                int[] added = addPosts(ranked, seenUrls, posts, PhotoPermission.ASK_FIRST, null, window, names);
                notes.add("#" + hashtag.trim() + ": " + posts.size() + " recent posts, " + added[0] + " from the match window, "
                        + added[1] + " photos");
            } catch (Exception ex) {
                log.atWarn().setMessage("Unable to read Instagram hashtag #" + hashtag.trim() + ": " + ex.getMessage()).log();
                notes.add("#" + hashtag.trim() + ": unable to read (" + ex.getMessage() + ")");
            }
        }
        log.atInfo().setMessage(NAME + ": " + ranked.size() + " photos for " + player.getName() + " (" + String.join("; ", notes) + ")").log();

        boolean preferLaterSlides = settings.isPreferLaterSlides();
        Comparator<Ranked> order = Comparator.comparingInt(Ranked::permissionRank)
                .thenComparing(r -> !r.mentionsPlayer())
                .thenComparing(r -> preferLaterSlides && r.coverPhoto())
                .thenComparing(r -> r.candidate().takenAt(), Comparator.nullsLast(Comparator.reverseOrder()));
        return ranked.stream().sorted(order)
                .limit(Math.max(1, settings.getMaxCandidates()))
                .map(Ranked::candidate)
                .toList();
    }

    /**
     * @return posts in the match window and photos added
     */
    private int[] addPosts(List<Ranked> ranked, Set<String> seenUrls, List<InstagramGraphClient.IgPost> posts,
                           PhotoPermission permission, String username, Instant[] window, Set<String> names) {
        PhotoPermission effective = permission != null ? permission : PhotoPermission.ASK_FIRST;
        int permissionRank = effective == PhotoPermission.ASK_FIRST ? 1 : 0;
        int inWindow = 0;
        int photos = 0;
        for (InstagramGraphClient.IgPost post : posts) {
            if (post.timestamp() == null || post.timestamp().toInstant().isBefore(window[0]) || post.timestamp().toInstant().isAfter(window[1])) {
                continue;
            }
            inWindow++;
            boolean mentions = mentionsPlayer(post.caption(), names);
            for (InstagramGraphClient.IgImage image : post.images()) {
                if (!seenUrls.add(image.mediaUrl())) {
                    continue;
                }
                photos++;
                String credit = username != null ? "\uD83D\uDCF8 @" + username : null;
                PhotoCandidate candidate = new PhotoCandidate(image.mediaUrl(), NAME, credit, post.caption(), post.timestamp(),
                        effective, post.permalink(), username);
                ranked.add(new Ranked(candidate, permissionRank, mentions, image.index() == 0));
            }
        }
        return new int[]{inWindow, photos};
    }

    /**
     * From a little before the match date until windowDays after it. Without a match, the last windowDays.
     */
    public static Instant[] window(Match match, int windowDays) {
        Instant now = Instant.now();
        int days = Math.max(1, windowDays);
        if (match == null || match.getDate() == null) {
            return new Instant[]{now.minus(Duration.ofDays(days)), now};
        }
        Instant matchDay = match.getDate().toInstant();
        return new Instant[]{matchDay.minus(WINDOW_START_SLACK), matchDay.plus(Duration.ofDays(days + 1))};
    }

    /**
     * Full name, surname and alternative names, lower case without accents. Very short names are skipped since
     * they match unrelated words.
     */
    static Set<String> playerNames(Player player) {
        Set<String> names = new LinkedHashSet<>();
        addName(names, player.getName());
        if (player.getName() != null) {
            String[] parts = player.getName().trim().split("\\s+");
            if (parts.length > 1) {
                addName(names, parts[parts.length - 1]);
            }
        }
        if (player.getAlternativeNames() != null) {
            for (AlternativePlayerName alternative : player.getAlternativeNames()) {
                addName(names, alternative.getValue());
            }
        }
        return names;
    }

    private static void addName(Set<String> names, String name) {
        if (name == null) {
            return;
        }
        String normalised = normalise(name).trim();
        if (normalised.length() >= 4) {
            names.add(normalised);
        }
    }

    static boolean mentionsPlayer(String caption, Set<String> names) {
        if (caption == null || caption.isBlank()) {
            return false;
        }
        String text = " " + normalise(caption).replaceAll("[^\\p{L}\\p{N}]+", " ") + " ";
        for (String name : names) {
            String pattern = " " + name.replaceAll("[^\\p{L}\\p{N}]+", " ").trim() + " ";
            if (text.contains(pattern)) {
                return true;
            }
        }
        return false;
    }

    private static String normalise(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }
}
