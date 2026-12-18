package com.ko.footballupdater.models;

import com.ko.footballupdater.photo.ManualUrlPhotoSource;

/**
 * How good a draft's standout photo is, worst first. A later photo search only replaces the photo with a better one.
 */
public enum PhotoTier {
    /** No standout image. */
    NONE,
    /** Standout image on the player's base image, no photo. */
    BASE_IMAGE,
    /** Automatic photo whose player match is flagged as unsure. */
    FLAGGED,
    /** Automatic photo with a confident player match. */
    CONFIDENT,
    /** Photo picked by the reviewer. */
    MANUAL;

    /** Part of the S3 file name of a standout image. */
    public static final String STANDOUT_IMAGE_MARKER = "_standout_stat_image_";

    public static PhotoTier of(Post post) {
        if (!hasStandoutImage(post)) {
            return NONE;
        }
        if (post.getPhotoSourceUrl() == null) {
            return BASE_IMAGE;
        }
        if (ManualUrlPhotoSource.NAME.equals(post.getPhotoSourceName())) {
            return MANUAL;
        }
        return Boolean.TRUE.equals(post.getPhotoMatchFlagged()) ? FLAGGED : CONFIDENT;
    }

    /**
     * True when the post's first image is a standout image.
     */
    public static boolean hasStandoutImage(Post post) {
        return PostType.STANDOUT_STATS_POST.equals(post.getPostType()) && !post.getImagesUrls().isEmpty()
                && post.getImagesUrls().get(0) != null && post.getImagesUrls().get(0).contains(STANDOUT_IMAGE_MARKER);
    }
}
