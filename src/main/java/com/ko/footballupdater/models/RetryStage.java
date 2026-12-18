package com.ko.footballupdater.models;

/**
 * A draft preparation stage the reviewer can run again from the review pages, or FAILED for every stage that
 * failed or fell back.
 */
public enum RetryStage {
    EDITOR(DraftStages.EDITOR),
    PHOTO(DraftStages.PHOTO),
    CAPTION(DraftStages.CAPTION),
    QA(DraftStages.QA),
    FAILED("failed stages");

    private final String label;

    RetryStage(String label) {
        this.label = label;
    }

    /** Shown to the reviewer, like "Vision QA". */
    public String getLabel() {
        return label;
    }
}
