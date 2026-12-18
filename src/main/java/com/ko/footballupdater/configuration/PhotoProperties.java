package com.ko.footballupdater.configuration;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for the standout photo pipeline.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "photo")
public class PhotoProperties {

    /**
     * Photo sources in priority order, e.g. NONE, MANUAL_URL or INSTAGRAM_FEED.
     */
    private List<String> sources = new ArrayList<>(List.of("NONE"));

    /**
     * NOOP (default, only reviewer-picked photos pass) or FACE_SIDECAR (face matching, see FaceMatchingProperties).
     */
    private String matcher = "NOOP";

    /**
     * CENTER (default) or VISION.
     */
    private String framer = "CENTER";

    /**
     * Automatic photos whose shorter side is below this many pixels are only used when no larger match is found,
     * since the standout canvas (1000px) would have to enlarge them and they look soft.
     */
    private int preferredMinShortSide = 1000;

    private long maxDownloadBytes = 10L * 1024 * 1024;

    private int downloadTimeoutSeconds = 10;

    /**
     * User-Agent sent when downloading photos. Some hosts, such as Wikimedia, refuse requests without a descriptive one.
     */
    private String userAgent = "football-updater/1.0 (+https://github.com/This-Is-Ko/football-updater)";

    /**
     * Largest image (width x height) that will be decoded, to avoid decompression bombs.
     */
    private long maxImagePixels = 40_000_000L;

    /**
     * Allow fetching from loopback, private and link-local addresses. Only for tests.
     */
    private boolean allowPrivateAddresses = false;

    private Instagram instagram = new Instagram();

    private Rescan rescan = new Rescan();

    /**
     * Searching pending drafts again for photos posted after the draft was made, see PhotoRescanService.
     * The schedule is scheduler.photoRescan.cron.
     */
    @Getter
    @Setter
    public static class Rescan {

        /**
         * Hours after the draft was made that the scheduled re-scan keeps looking. It also stops at the end of the
         * match window (photo.instagram.windowDays).
         */
        private int maxHours = 36;

        /**
         * Most drafts searched per scheduled run, oldest first.
         */
        private int maxDraftsPerRun = 20;

        /**
         * How much higher the match confidence of a new photo must be to replace an automatic photo of the same tier.
         */
        private double minConfidenceGain = 0.05;

        /**
         * Photos remembered per draft as already turned down by the matcher.
         */
        private int maxSeenPhotos = 200;
    }

    /**
     * INSTAGRAM_FEED source settings. The accounts themselves are managed on the Photo Accounts page.
     */
    @Getter
    @Setter
    public static class Instagram {

        /**
         * Hashtags to search for fan photos, without the #. Instagram allows 30 unique hashtags per 7 days.
         * Photos found this way are always ASK_FIRST.
         */
        private List<String> hashtags = new ArrayList<>();

        /**
         * Days after the match date that posts are still considered from the match.
         */
        private int windowDays = 3;

        /**
         * Recent posts read per account.
         */
        private int postsPerAccount = 25;

        /**
         * Most candidates handed to the matcher per post, since each one is downloaded and face matched.
         */
        private int maxCandidates = 30;

        /**
         * Try carousel slides 2 onwards before the cover photo, which more people have already seen.
         */
        private boolean preferLaterSlides = true;

        private int timeoutSeconds = 15;
    }
}
