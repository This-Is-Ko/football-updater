package com.ko.footballupdater.photo;

import com.ko.footballupdater.configuration.PhotoProperties;
import com.ko.footballupdater.models.Match;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.form.ImageGenParams;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Picks the configured photo sources, matcher and framer, and turns a photo into a framed standout background.
 */
@Slf4j
@Service
public class PhotoPipelineService {

    public static final int STANDOUT_CANVAS_SIZE = 1000;

    /**
     * A photo ready to use as the standout background.
     */
    public record SelectedPhoto(PhotoCandidate candidate, BufferedImage image, ImageGenParams imageGenParams, MatchResult matchResult) {
    }

    /**
     * The photo found, if any, and short notes on what was searched and why photos were skipped, for the reviewer.
     */
    public record AutomaticPhotoSearch(Optional<SelectedPhoto> photo, List<String> notes) {

        public static AutomaticPhotoSearch none(String note) {
            return new AutomaticPhotoSearch(Optional.empty(), List.of(note));
        }
    }

    /**
     * Lets a caller skip candidates during an automatic search, for example ones already checked by an earlier
     * search or ones that aren't better than the draft's current photo.
     */
    public interface CandidateFilter {

        CandidateFilter ANY = new CandidateFilter() {
        };

        /**
         * False to skip the candidate without downloading it.
         */
        default boolean shouldTry(PhotoCandidate candidate) {
            return true;
        }

        /**
         * Why a photo that passed the matcher isn't used, or null to use it.
         */
        default String rejectReason(PhotoCandidate candidate, MatchResult result) {
            return null;
        }

        /**
         * Called for each photo the matcher rejected.
         */
        default void matcherRejected(PhotoCandidate candidate, MatchResult result) {
        }
    }

    // Rejections listed one by one on the draft, the rest are counted
    static final int MAX_REJECTION_NOTES = 5;

    @Autowired
    private PhotoProperties photoProperties;

    @Autowired
    private List<PhotoSource> photoSources;

    @Autowired
    private List<PlayerMatcher> playerMatchers;

    @Autowired
    private List<Framer> framers;

    @Autowired
    private ImageFetcher imageFetcher;

    @Autowired
    private ManualUrlPhotoSource manualUrlPhotoSource;

    /**
     * Sources from photo.sources in priority order. Unknown names are skipped.
     */
    public List<PhotoSource> activeSources() {
        List<PhotoSource> active = new ArrayList<>();
        for (String name : photoProperties.getSources()) {
            String trimmed = name.trim().toUpperCase(Locale.ROOT);
            photoSources.stream().filter(source -> source.name().equals(trimmed)).findFirst()
                    .ifPresentOrElse(active::add, () -> log.atWarn().setMessage("Unknown photo source " + trimmed).log());
        }
        return active;
    }

    /**
     * The configured matcher. Falls back to NOOP for unknown names, which never passes automatic photos.
     */
    public PlayerMatcher matcher() {
        String name = photoProperties.getMatcher().trim().toUpperCase(Locale.ROOT);
        return playerMatchers.stream().filter(matcher -> matcher.name().equals(name)).findFirst()
                .orElseGet(() -> {
                    log.atWarn().setMessage("Unknown photo matcher " + name + ", using " + NoOpPlayerMatcher.NAME).log();
                    return playerMatchers.stream().filter(m -> m.name().equals(NoOpPlayerMatcher.NAME)).findFirst().orElseThrow();
                });
    }

    /**
     * The configured framer. Falls back to CENTER for unknown names.
     */
    public Framer framer() {
        String name = photoProperties.getFramer().trim().toUpperCase(Locale.ROOT);
        return framers.stream().filter(framer -> framer.name().equals(name)).findFirst()
                .orElseGet(() -> {
                    log.atWarn().setMessage("Unknown photo framer " + name + ", using " + CenterFramer.NAME).log();
                    return framers.stream().filter(f -> f.name().equals(CenterFramer.NAME)).findFirst().orElseThrow();
                });
    }

    /**
     * Try the configured sources in order and return the first candidate that downloads and passes the matcher,
     * preferring photos big enough for the canvas (photo.preferredMinShortSide).
     */
    public Optional<SelectedPhoto> findAutomaticPhoto(Post post) {
        return searchAutomaticPhoto(post).photo();
    }

    /**
     * Like {@link #findAutomaticPhoto(Post)}, also returning notes on why no photo was found.
     */
    public AutomaticPhotoSearch searchAutomaticPhoto(Post post) {
        return searchAutomaticPhoto(post, CandidateFilter.ANY);
    }

    /**
     * Like {@link #searchAutomaticPhoto(Post)}, skipping candidates the filter turns down.
     */
    public AutomaticPhotoSearch searchAutomaticPhoto(Post post, CandidateFilter filter) {
        if (post.getPlayer() == null) {
            return AutomaticPhotoSearch.none("No player on the post");
        }
        List<String> notes = new ArrayList<>();
        List<String> unknown = unknownSourceNames();
        if (!unknown.isEmpty()) {
            notes.add("Unknown photo sources in PHOTO_SOURCES: " + String.join(", ", unknown));
        }
        // NONE finds nothing and MANUAL_URL only takes photos the reviewer pastes
        List<PhotoSource> sources = activeSources().stream()
                .filter(source -> !NoPhotoSource.NAME.equals(source.name()) && !ManualUrlPhotoSource.NAME.equals(source.name()))
                .toList();
        if (sources.isEmpty()) {
            notes.add("No automatic photo sources configured (PHOTO_SOURCES=" + String.join(",", photoProperties.getSources()) + ")");
            logSearch(post, notes);
            return new AutomaticPhotoSearch(Optional.empty(), notes);
        }
        Match match = post.getPlayerMatchPerformanceStats() != null ? post.getPlayerMatchPerformanceStats().getMatch() : null;
        PlayerMatcher matcher = matcher();
        SmallPhoto smallFallback = null;
        for (PhotoSource source : sources) {
            List<PhotoCandidate> candidates;
            List<String> sourceNotes = new ArrayList<>();
            try {
                candidates = source.findCandidates(post.getPlayer(), match, sourceNotes);
            } catch (Exception ex) {
                log.atWarn().setMessage("Photo source " + source.name() + " failed").setCause(ex).log();
                sourceNotes.forEach(note -> notes.add(source.name() + " " + note));
                notes.add(source.name() + " failed: " + ex.getMessage());
                continue;
            }
            sourceNotes.forEach(note -> notes.add(source.name() + " " + note));
            notes.add(source.name() + ": " + candidates.size() + " candidate photos");
            int rejected = 0;
            int skipped = 0;
            int number = 0;
            for (PhotoCandidate candidate : candidates) {
                number++;
                if (!filter.shouldTry(candidate)) {
                    skipped++;
                    continue;
                }
                try {
                    BufferedImage image = imageFetcher.fetchImage(candidate.url());
                    MatchResult result = matcher.match(post.getPlayer(), candidate, image);
                    if (!result.passed()) {
                        log.atInfo().setMessage("Photo candidate rejected by " + matcher.name() + ": " + result.reasons())
                                .addKeyValue("postId", post.getId()).log();
                        filter.matcherRejected(candidate, result);
                        if (++rejected <= MAX_REJECTION_NOTES) {
                            notes.add(source.name() + " photo " + number + " rejected by " + matcher.name() + ": "
                                    + String.join(", ", result.reasons()) + describe(candidate));
                        }
                        continue;
                    }
                    String notUsed = filter.rejectReason(candidate, result);
                    if (notUsed != null) {
                        if (++rejected <= MAX_REJECTION_NOTES) {
                            notes.add(source.name() + " photo " + number + " not used: " + notUsed + describe(candidate));
                        }
                        continue;
                    }
                    int shortSide = Math.min(image.getWidth(), image.getHeight());
                    if (shortSide < photoProperties.getPreferredMinShortSide()) {
                        // Keep looking for a sharper photo, but remember the largest small one in case there is none
                        if (++rejected <= MAX_REJECTION_NOTES) {
                            notes.add(source.name() + " photo " + number + " is small (" + image.getWidth() + "x" + image.getHeight()
                                    + "), looking for a larger one" + describe(candidate));
                        }
                        if (smallFallback == null || shortSide > Math.min(smallFallback.image().getWidth(), smallFallback.image().getHeight())) {
                            smallFallback = new SmallPhoto(candidate, image, result);
                        }
                        continue;
                    }
                    logSearch(post, notes);
                    return new AutomaticPhotoSearch(Optional.of(new SelectedPhoto(candidate, image, framer().frame(image, STANDOUT_CANVAS_SIZE), result)), notes);
                } catch (Exception ex) {
                    log.atWarn().setMessage("Photo candidate from " + source.name() + " failed").setCause(ex).addKeyValue("postId", post.getId()).log();
                    if (++rejected <= MAX_REJECTION_NOTES) {
                        notes.add(source.name() + " photo " + number + " failed: " + ex.getMessage() + describe(candidate));
                    }
                }
            }
            if (rejected > MAX_REJECTION_NOTES) {
                notes.add(source.name() + ": " + (rejected - MAX_REJECTION_NOTES) + " more photos rejected");
            }
            if (skipped > 0) {
                notes.add(source.name() + ": " + skipped + " photos already checked");
            }
        }
        if (smallFallback != null) {
            BufferedImage image = smallFallback.image();
            notes.add("No photo of at least " + photoProperties.getPreferredMinShortSide() + "px found, using the largest match ("
                    + image.getWidth() + "x" + image.getHeight() + "), which is enlarged and may look soft" + describe(smallFallback.candidate()));
            logSearch(post, notes);
            return new AutomaticPhotoSearch(Optional.of(new SelectedPhoto(smallFallback.candidate(), image,
                    framer().frame(image, STANDOUT_CANVAS_SIZE), smallFallback.matchResult())), notes);
        }
        logSearch(post, notes);
        return new AutomaticPhotoSearch(Optional.empty(), notes);
    }

    private record SmallPhoto(PhotoCandidate candidate, BufferedImage image, MatchResult matchResult) {
    }

    private List<String> unknownSourceNames() {
        List<String> unknown = new ArrayList<>();
        for (String name : photoProperties.getSources()) {
            String trimmed = name.trim().toUpperCase(Locale.ROOT);
            if (!trimmed.isEmpty() && photoSources.stream().noneMatch(source -> source.name().equals(trimmed))) {
                unknown.add(trimmed);
            }
        }
        return unknown;
    }

    private static String describe(PhotoCandidate candidate) {
        String where = candidate.pageUrl() != null ? candidate.pageUrl() : candidate.account() != null ? "@" + candidate.account() : null;
        return where != null ? " (" + where + ")" : "";
    }

    private static void logSearch(Post post, List<String> notes) {
        log.atInfo().setMessage("Automatic photo search for " + post.getPlayer().getName() + ": " + String.join("; ", notes))
                .addKeyValue("postId", post.getId()).log();
    }

    /**
     * Download, match and frame a photo URL pasted by the reviewer.
     */
    public SelectedPhoto prepareManualPhoto(Post post, String url, String licence) throws ImageFetchException {
        PhotoCandidate candidate = manualUrlPhotoSource.candidate(url.trim(), licence != null ? licence.trim() : null);
        BufferedImage image = imageFetcher.fetchImage(candidate.url());
        MatchResult result = matcher().match(post.getPlayer(), candidate, image);
        if (!result.passed()) {
            throw new ImageFetchException("Photo rejected: " + String.join(", ", result.reasons()));
        }
        return new SelectedPhoto(candidate, image, framer().frame(image, STANDOUT_CANVAS_SIZE), result);
    }
}
