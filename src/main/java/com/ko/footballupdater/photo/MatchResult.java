package com.ko.footballupdater.photo;

import java.util.List;

/**
 * Whether a photo shows the right player.
 *
 * @param confidence 0 to 1
 * @param retryable  the photo wasn't really checked (matcher down, too few reference photos), so trying it again
 *                   later can give another answer
 */
public record MatchResult(double confidence, boolean passed, List<String> reasons, boolean retryable) {

    public MatchResult(double confidence, boolean passed, List<String> reasons) {
        this(confidence, passed, reasons, false);
    }

    public static MatchResult pass(double confidence, String reason) {
        return new MatchResult(confidence, true, List.of(reason));
    }

    public static MatchResult fail(String reason) {
        return new MatchResult(0, false, List.of(reason));
    }

    /**
     * Not checked this time, for example because the matcher is unavailable.
     */
    public static MatchResult failRetryable(String reason) {
        return new MatchResult(0, false, List.of(reason), true);
    }
}
