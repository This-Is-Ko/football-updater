package com.ko.footballupdater.models;

/**
 * Where one draft preparation stage (editor, photo, caption, vision QA) is.
 * A null stage status means the draft was made before stages were tracked.
 */
public enum StageStatus {
    /** Waiting for an earlier stage. */
    PENDING,
    /** Running now. */
    RUNNING,
    /** Finished with its normal result. */
    DONE,
    /** Finished, but the LLM failed so a non-LLM fallback was used. */
    FALLBACK,
    /** Not run on purpose, for example the LLM is off or the stage doesn't apply. */
    SKIPPED,
    /** Ran and failed, so there is no result. */
    FAILED;

    public boolean isUnfinished() {
        return this == PENDING || this == RUNNING;
    }
}
