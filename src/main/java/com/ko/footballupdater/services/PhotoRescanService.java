package com.ko.footballupdater.services;

import com.ko.footballupdater.configuration.FaceMatchingProperties;
import com.ko.footballupdater.configuration.PhotoProperties;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Match;
import com.ko.footballupdater.models.PhotoTier;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.photo.InstagramFeedPhotoSource;
import com.ko.footballupdater.photo.ManualUrlPhotoSource;
import com.ko.footballupdater.photo.MatchResult;
import com.ko.footballupdater.photo.NoOpPlayerMatcher;
import com.ko.footballupdater.photo.NoPhotoSource;
import com.ko.footballupdater.photo.PhotoCandidate;
import com.ko.footballupdater.models.PhotoPermission;
import com.ko.footballupdater.photo.PhotoPipelineService;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.utils.OpenEntityManagerRunner;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Searches a pending draft again for a standout photo, for photos the club posted after the draft was made, and
 * redraws the standout image when a better photo turns up. Runs from the "Search photos again" button on the review
 * page and on a schedule (scheduler.photoRescan.cron).
 */
@Slf4j
@Service
public class PhotoRescanService {

    /** Who asked for the search. The button may use photos that need the owner's permission, the schedule doesn't. */
    public enum Trigger {
        BUTTON,
        SCHEDULED
    }

    public enum Outcome {
        UPGRADED,
        NO_BETTER,
        NOT_ELIGIBLE,
        FAILED,
        /** The search runs in the background. */
        STARTED
    }

    public record RescanResult(Outcome outcome, String message) {
    }

    public record RunSummary(int searched, int upgraded, int failed) {
    }

    // Seen keys of photos that need the owner's permission: only the scheduled search skips them
    static final String ASK_FIRST_PREFIX = "a:";
    static final String SEARCHING_NOTE = "searching again for a newer photo";
    private static final String BUSY = "Another action is running on this draft, try again in a moment";
    private static final int PENDING_DRAFTS_READ = 200;
    private static final int MAX_LLM_REASON = 2000;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private PostService postService;

    @Autowired
    private DraftReviewService draftReviewService;

    @Autowired
    private PhotoPipelineService photoPipelineService;

    @Autowired
    private PhotoProperties photoProperties;

    @Autowired(required = false)
    private FaceMatchingProperties faceMatchingProperties;

    @Autowired
    private DraftLocks draftLocks;

    @Autowired
    private OpenEntityManagerRunner openEntityManagerRunner;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "photo-rescan");
        thread.setDaemon(true);
        return thread;
    });

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    @Value("${scheduler.zone:UTC}")
    private String zone = "UTC";

    private Clock clock = Clock.systemUTC();

    /** For tests. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /**
     * Search pending drafts that could still get a better photo, oldest first, up to photo.rescan.maxDraftsPerRun.
     */
    public RunSummary rescanPending() {
        Instant now = clock.instant();
        List<Post> drafts = postRepository.findByDraftStatusOrderByDateGeneratedAsc(DraftStatus.PENDING_REVIEW, PageRequest.of(0, PENDING_DRAFTS_READ));
        int max = Math.max(0, photoProperties.getRescan().getMaxDraftsPerRun());
        int searched = 0;
        int upgraded = 0;
        int failed = 0;
        for (Post draft : drafts) {
            if (searched >= max) {
                break;
            }
            if (ineligibleReason(draft, Trigger.SCHEDULED, now) != null) {
                continue;
            }
            searched++;
            try {
                RescanResult result = rescan(draft.getId(), Trigger.SCHEDULED);
                if (result.outcome() == Outcome.UPGRADED) {
                    upgraded++;
                } else if (result.outcome() == Outcome.FAILED) {
                    failed++;
                }
            } catch (Exception ex) {
                failed++;
                log.atWarn().setMessage("Scheduled photo search failed").setCause(ex).addKeyValue("postId", draft.getId()).log();
            }
        }
        return new RunSummary(searched, upgraded, failed);
    }

    /**
     * Search one draft again and use the photo found if it's better than the current one. Waits for the search.
     */
    public RescanResult rescan(Integer postId, Trigger trigger) {
        if (!draftLocks.tryLock(postId)) {
            return new RescanResult(Outcome.NOT_ELIGIBLE, BUSY);
        }
        try {
            Started started = start(postId, trigger);
            if (started.refused() != null) {
                return started.refused();
            }
            return complete(postId, trigger, started);
        } finally {
            draftLocks.unlock(postId);
        }
    }

    /**
     * Start searching one draft again in the background, for the review page button: the search can take minutes
     * with face matching. The photo stage shows the search as running and the page refreshes until it's done.
     */
    public RescanResult rescanInBackground(Integer postId) {
        if (!draftLocks.tryLock(postId)) {
            return new RescanResult(Outcome.NOT_ELIGIBLE, BUSY);
        }
        boolean handedOff = false;
        try {
            Started started = start(postId, Trigger.BUTTON);
            if (started.refused() != null) {
                return started.refused();
            }
            executor.submit(() -> {
                try {
                    RescanResult result = openEntityManagerRunner.run(() -> complete(postId, Trigger.BUTTON, started));
                    log.atInfo().setMessage("Photo search again from the review page: " + result.message())
                            .addKeyValue("postId", postId).addKeyValue("outcome", result.outcome()).log();
                } catch (Exception ex) {
                    log.atWarn().setMessage("Photo search again from the review page failed").setCause(ex).addKeyValue("postId", postId).log();
                    try {
                        openEntityManagerRunner.run(() -> {
                            postRepository.findById(postId).ifPresent(post -> restoreStage(post, started.previousStatus(), started.previousNote()));
                            return null;
                        });
                    } catch (Exception restoreEx) {
                        log.atWarn().setMessage("Unable to reset the photo stage").setCause(restoreEx).addKeyValue("postId", postId).log();
                    }
                } finally {
                    draftLocks.unlock(postId);
                }
            });
            handedOff = true;
            return new RescanResult(Outcome.STARTED, "Searching for a newer photo, the draft updates when it's done");
        } finally {
            if (!handedOff) {
                draftLocks.unlock(postId);
            }
        }
    }

    /**
     * The photo stage before the search, or why the draft can't be searched.
     */
    record Started(StageStatus previousStatus, String previousNote, RescanResult refused) {
    }

    private Started start(Integer postId, Trigger trigger) {
        Post post = postService.getPostById(postId);
        String ineligible = ineligibleReason(post, trigger, clock.instant());
        if (ineligible == null) {
            try {
                draftReviewService.standoutStats(post);
            } catch (IllegalStateException ex) {
                ineligible = ex.getMessage();
            }
        }
        if (ineligible != null) {
            return new Started(null, null, new RescanResult(Outcome.NOT_ELIGIBLE, ineligible));
        }
        Started started = new Started(post.getPhotoStatus(), post.getPhotoNote(), null);
        // Shows the search on the review pages and holds off the other review actions until it's done
        post.setPhotoStage(StageStatus.RUNNING, SEARCHING_NOTE);
        postRepository.save(post);
        return started;
    }

    private RescanResult complete(Integer postId, Trigger trigger, Started started) {
        Instant now = clock.instant();
        StageStatus previousStatus = started.previousStatus();
        String previousNote = started.previousNote();
        Optional<Post> loaded = postRepository.findById(postId);
        if (loaded.isEmpty()) {
            return new RescanResult(Outcome.NOT_ELIGIBLE, "The draft was deleted");
        }
        Post post = loaded.get();
        PhotoTier currentTier = PhotoTier.of(post);
        RescanFilter filter = new RescanFilter(post, currentTier, trigger);
        DraftReviewService.StandoutStats stats;
        PhotoPipelineService.AutomaticPhotoSearch search;
        try {
            stats = draftReviewService.standoutStats(post);
            search = photoPipelineService.searchAutomaticPhoto(post, filter);
        } catch (Exception ex) {
            log.atWarn().setMessage("Photo search again failed").setCause(ex).addKeyValue("postId", postId).log();
            postRepository.findById(postId).ifPresent(failed -> {
                recordSearch(failed, filter, now);
                failed.setPhotoStage(previousStatus, previousNote);
                postRepository.save(failed);
            });
            return new RescanResult(Outcome.FAILED, "Photo search failed: " + ex.getMessage());
        }

        Optional<Post> reloaded = postRepository.findById(postId);
        if (reloaded.isEmpty() || !DraftStatus.PENDING_REVIEW.equals(reloaded.get().getDraftStatus())) {
            reloaded.ifPresent(changed -> restoreStage(changed, previousStatus, previousNote));
            return new RescanResult(Outcome.NOT_ELIGIBLE, "The draft changed during the search, nothing was replaced");
        }
        Post fresh = reloaded.get();
        recordSearch(fresh, filter, now);

        if (search.photo().isEmpty()) {
            fresh.setPhotoStage(previousStatus, previousNote);
            fresh.setLlmReason(withSearchNotes(fresh, search.notes(), "searched again " + format(now), false, null));
            postRepository.save(fresh);
            log.atInfo().setMessage("Photo search again found no better photo").addKeyValue("postId", postId)
                    .addKeyValue("trigger", trigger).log();
            return new RescanResult(Outcome.NO_BETTER, "No better photo found yet, the photo search notes on the draft say what was checked");
        }

        PhotoPipelineService.SelectedPhoto photo = search.photo().get();
        try {
            draftReviewService.regenerateStandout(fresh, stats, photo);
        } catch (Exception ex) {
            log.atWarn().setMessage("Unable to redraw the standout image with the newer photo").setCause(ex).addKeyValue("postId", postId).log();
            fresh.setPhotoStage(previousStatus, previousNote);
            postRepository.save(fresh);
            return new RescanResult(Outcome.FAILED, "Found a newer photo but couldn't draw the standout image on it: " + ex.getMessage());
        }
        String from = from(photo.candidate());
        fresh.setPhotoUpgradedAt(Date.from(now));
        fresh.setPhotoStage(StageStatus.DONE, "newer photo found " + format(now) + " from " + from + ", replaced " + describe(currentTier));
        fresh.setLlmReason(withSearchNotes(fresh, List.of(), null, true, from));
        postRepository.save(fresh);
        log.atInfo().setMessage("Photo search again replaced the standout photo").addKeyValue("postId", postId)
                .addKeyValue("trigger", trigger).addKeyValue("from", from).addKeyValue("replaced", currentTier).log();
        return new RescanResult(Outcome.UPGRADED, "Found a better photo from " + from + " and redrew the standout image, check it before approving");
    }

    /**
     * Why the draft can't be searched again now, or null when it can.
     */
    public String ineligibleReason(Post post, Trigger trigger, Instant now) {
        if (!DraftStatus.PENDING_REVIEW.equals(post.getDraftStatus())) {
            return "Post is not pending review";
        }
        if (post.isPostedStatus()) {
            return "Post has already been posted";
        }
        if (post.isProcessing()) {
            return "The draft is still being prepared (waiting for " + post.getWaitingFor() + "), try again when it's ready";
        }
        if (post.getPlayer() == null || post.getPlayerMatchPerformanceStats() == null) {
            return "Only player posts can use a photo";
        }
        if (!hasAutomaticSource()) {
            return "No automatic photo sources configured (PHOTO_SOURCES)";
        }
        if (NoOpPlayerMatcher.NAME.equalsIgnoreCase(photoProperties.getMatcher().trim())) {
            return "PHOTO_MATCHER is NOOP, which never accepts automatic photos";
        }
        if (trigger == Trigger.BUTTON) {
            return null;
        }
        if (post.getPhotoStatus() == null || post.getPhotoStatus() == StageStatus.SKIPPED) {
            return "Not a standout pick";
        }
        PhotoTier tier = PhotoTier.of(post);
        if (tier == PhotoTier.CONFIDENT || tier == PhotoTier.MANUAL) {
            return "Already has a good photo";
        }
        if (post.getDateGenerated() != null
                && now.isAfter(post.getDateGenerated().toInstant().plus(Duration.ofHours(photoProperties.getRescan().getMaxHours())))) {
            return "Past photo.rescan.maxHours";
        }
        Match match = post.getPlayerMatchPerformanceStats().getMatch();
        if (match != null && match.getDate() != null
                && now.isAfter(InstagramFeedPhotoSource.window(match, photoProperties.getInstagram().getWindowDays())[1])) {
            return "Past the match window";
        }
        return null;
    }

    /**
     * True when searching again can find anything: an automatic photo source and a real matcher are configured.
     */
    public boolean isAvailable() {
        return hasAutomaticSource() && !NoOpPlayerMatcher.NAME.equalsIgnoreCase(photoProperties.getMatcher().trim());
    }

    private boolean hasAutomaticSource() {
        return photoProperties.getSources().stream()
                .map(name -> name.trim().toUpperCase(Locale.ROOT))
                .anyMatch(name -> !name.isEmpty() && !NoPhotoSource.NAME.equals(name) && !ManualUrlPhotoSource.NAME.equals(name));
    }

    /**
     * True when a photo of the found tier and confidence should replace the current one. A reviewer's photo is only
     * replaced from the button, and only by a confident match. Automatic photos of the same tier need a clearly higher
     * confidence, so the image doesn't change back and forth.
     */
    public static boolean isUpgrade(PhotoTier current, Double currentConfidence, PhotoTier found, double foundConfidence,
                                    Trigger trigger, double minConfidenceGain) {
        if (current == PhotoTier.MANUAL) {
            return trigger == Trigger.BUTTON && found == PhotoTier.CONFIDENT;
        }
        if (found.ordinal() > current.ordinal()) {
            return true;
        }
        if (found == current && (current == PhotoTier.FLAGGED || current == PhotoTier.CONFIDENT)) {
            return foundConfidence >= (currentConfidence != null ? currentConfidence : 0) + minConfidenceGain;
        }
        return false;
    }

    /**
     * Identifies a photo across searches. Instagram's signed media URLs change their query string, not the file.
     */
    static String photoKey(String url) {
        String base = url == null ? "" : url;
        int query = base.indexOf('?');
        if (query >= 0) {
            base = base.substring(0, query);
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private double confidentSimilarity() {
        return (faceMatchingProperties != null ? faceMatchingProperties : new FaceMatchingProperties()).getConfidentSimilarity();
    }

    /**
     * Skips photos already checked and the current photo, and turns down photos that aren't better.
     */
    class RescanFilter implements PhotoPipelineService.CandidateFilter {

        private final Set<String> seen;
        private final List<String> newlySeen = new ArrayList<>();
        private final String currentKey;
        private final PhotoTier currentTier;
        private final Double currentConfidence;
        private final Trigger trigger;

        RescanFilter(Post post, PhotoTier currentTier, Trigger trigger) {
            this.seen = parseSeen(post.getPhotoRescanSeen());
            this.currentKey = post.getPhotoSourceUrl() != null ? photoKey(post.getPhotoSourceUrl()) : null;
            this.currentTier = currentTier;
            this.currentConfidence = post.getPhotoMatchConfidence();
            this.trigger = trigger;
        }

        @Override
        public boolean shouldTry(PhotoCandidate candidate) {
            String key = photoKey(candidate.url());
            if (key.equals(currentKey) || seen.contains(key)) {
                return false;
            }
            return trigger == Trigger.BUTTON || !seen.contains(ASK_FIRST_PREFIX + key);
        }

        @Override
        public void matcherRejected(PhotoCandidate candidate, MatchResult result) {
            if (!result.retryable()) {
                newlySeen.add(photoKey(candidate.url()));
            }
        }

        @Override
        public String rejectReason(PhotoCandidate candidate, MatchResult result) {
            String key = photoKey(candidate.url());
            if (trigger == Trigger.SCHEDULED && PhotoPermission.ASK_FIRST.equals(candidate.permission())) {
                newlySeen.add(ASK_FIRST_PREFIX + key);
                return "matches but needs the owner's permission, press \"Search photos again\" to use it";
            }
            PhotoTier found = result.confidence() < confidentSimilarity() ? PhotoTier.FLAGGED : PhotoTier.CONFIDENT;
            if (!isUpgrade(currentTier, currentConfidence, found, result.confidence(), trigger,
                    photoProperties.getRescan().getMinConfidenceGain())) {
                // The current photo only gets better, so this one won't be better later either
                newlySeen.add(key);
                return String.format(Locale.ROOT, "not better than the current photo (match %.2f)", result.confidence());
            }
            return null;
        }

        List<String> newlySeen() {
            return newlySeen;
        }
    }

    static Set<String> parseSeen(String stored) {
        Set<String> keys = new LinkedHashSet<>();
        if (stored != null && !stored.isBlank()) {
            keys.addAll(Arrays.asList(stored.trim().split("\\s+")));
        }
        return keys;
    }

    private void recordSearch(Post post, RescanFilter filter, Instant now) {
        post.setPhotoRescanCount((post.getPhotoRescanCount() != null ? post.getPhotoRescanCount() : 0) + 1);
        post.setPhotoLastRescanAt(Date.from(now));
        if (filter.newlySeen().isEmpty()) {
            return;
        }
        Set<String> keys = parseSeen(post.getPhotoRescanSeen());
        keys.addAll(filter.newlySeen());
        List<String> kept = new ArrayList<>(keys);
        int max = Math.max(1, photoProperties.getRescan().getMaxSeenPhotos());
        if (kept.size() > max) {
            kept = kept.subList(kept.size() - max, kept.size());
        }
        post.setPhotoRescanSeen(String.join(" ", kept));
    }

    private void restoreStage(Post post, StageStatus previousStatus, String previousNote) {
        if (post.getPhotoStatus() == StageStatus.RUNNING && SEARCHING_NOTE.equals(post.getPhotoNote())) {
            post.setPhotoStage(previousStatus, previousNote);
            postRepository.save(post);
        }
    }

    /**
     * The editor reason with the photo search notes replaced. After an upgrade the old note on which image the
     * standout uses is swapped for the new photo.
     */
    static String withSearchNotes(Post post, List<String> notes, String heading, boolean upgraded, String from) {
        String reason = post.getLlmReasonSummary() != null ? post.getLlmReasonSummary() : "";
        if (upgraded) {
            reason = reason.replaceAll("\\s*\\(standout image [^)]*\\)", "").trim()
                    + " (standout image uses a photo from " + from + ", found by a later search)";
        }
        if (!notes.isEmpty()) {
            List<String> all = new ArrayList<>();
            if (heading != null) {
                all.add(heading);
            }
            all.addAll(notes);
            reason = reason + Post.PHOTO_SEARCH_MARKER + String.join("; ", all) + ".";
        }
        reason = reason.trim();
        return reason.length() > MAX_LLM_REASON ? reason.substring(0, MAX_LLM_REASON) : reason;
    }

    private static String from(PhotoCandidate candidate) {
        if (candidate.account() != null && !candidate.account().isBlank()) {
            return "@" + candidate.account();
        }
        return candidate.sourceName();
    }

    private static String describe(PhotoTier tier) {
        return switch (tier) {
            case NONE -> "no standout image";
            case BASE_IMAGE -> "the player base image";
            case FLAGGED -> "an unsure match";
            case CONFIDENT -> "the previous photo";
            case MANUAL -> "the reviewer's photo";
        };
    }

    private String format(Instant instant) {
        ZoneId zoneId;
        try {
            zoneId = ZoneId.of(zone);
        } catch (Exception ex) {
            zoneId = ZoneId.of("UTC");
        }
        return DateTimeFormatter.ofPattern("HH:mm dd/MM").withZone(zoneId).format(instant);
    }
}
