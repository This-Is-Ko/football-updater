package com.ko.footballupdater.models;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns a draft's preparation stages into what the review pages show: one badge per stage that says it is
 * pending, running, or what it came to, and one overall state for the draft.
 */
public final class DraftStages {

    public static final String EDITOR = "Editor";
    public static final String PHOTO = "Photo";
    public static final String CAPTION = "Caption";
    public static final String QA = "Vision QA";

    static final int MAX_NOTE_LENGTH = 500;

    /** How a badge looks: ok is green, warn amber, error red, running blue, pending grey, muted light. */
    public enum Tone {
        PENDING("bg-secondary"),
        RUNNING("bg-primary"),
        OK("bg-success"),
        WARN("bg-warning text-dark"),
        ERROR("bg-danger"),
        MUTED("bg-light text-dark border");

        private final String cssClass;

        Tone(String cssClass) {
            this.cssClass = cssClass;
        }

        public String getCssClass() {
            return cssClass;
        }
    }

    /**
     * @param stage stage name, like "Vision QA"
     * @param text  short state or outcome, like "Pending" or "2 warnings"
     * @param note  why, for skipped, fallback and failed stages, may be null
     * @param retryStage       the stage a Retry button on this badge runs again, null for no button
     * @param retryHighlighted true when the stage failed or fell back, so the button stands out
     */
    public record StageBadge(String stage, String text, Tone tone, String note, RetryStage retryStage, boolean retryHighlighted) {

        public StageBadge(String stage, String text, Tone tone, String note) {
            this(stage, text, tone, note, null, false);
        }

        StageBadge withRetry(RetryStage retryStage, boolean retryHighlighted) {
            return new StageBadge(stage, text, tone, note, retryStage, retryHighlighted);
        }

        // Bean-style getters for the Thymeleaf templates
        public RetryStage getRetryStage() {
            return retryStage;
        }

        public boolean isRetryHighlighted() {
            return retryHighlighted;
        }

        /** "Retry" for a stage that failed or fell back, "Redo" for one that worked. */
        public String getRetryLabel() {
            return retryHighlighted ? "Retry" : "Redo";
        }

        public String getStage() {
            return stage;
        }

        public String getText() {
            return text;
        }

        public String getNote() {
            return note;
        }

        public String getCssClass() {
            return tone.getCssClass();
        }

        public boolean isRunning() {
            return tone == Tone.RUNNING;
        }
    }

    private DraftStages() {
    }

    /** Trims a note to fit its column; blank notes become null. */
    public static String note(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        String trimmed = note.strip().replaceAll("\\s+", " ");
        return trimmed.length() <= MAX_NOTE_LENGTH ? trimmed : trimmed.substring(0, MAX_NOTE_LENGTH - 1) + "…";
    }

    public static boolean isProcessing(Post post) {
        return unfinished(post.getEditorStatus()) || unfinished(post.getPhotoStatus())
                || unfinished(post.getCaptionStatus()) || unfinished(post.getQaStatus());
    }

    /**
     * The first stage still pending or running, or null when none is.
     */
    public static String waitingFor(Post post) {
        if (unfinished(post.getEditorStatus())) {
            return EDITOR;
        }
        if (unfinished(post.getPhotoStatus())) {
            return PHOTO;
        }
        if (unfinished(post.getCaptionStatus())) {
            return CAPTION;
        }
        if (unfinished(post.getQaStatus())) {
            return QA;
        }
        return null;
    }

    public static List<StageBadge> badges(Post post) {
        List<StageBadge> badges = new ArrayList<>();
        badges.add(withRetry(post, editor(post), RetryStage.EDITOR));
        badges.add(withRetry(post, photo(post), RetryStage.PHOTO));
        badges.add(withRetry(post, caption(post), RetryStage.CAPTION));
        badges.add(withRetry(post, qa(post), RetryStage.QA));
        return badges;
    }

    private static StageBadge withRetry(Post post, StageBadge badge, RetryStage stage) {
        return canRetry(post, stage) ? badge.withRetry(stage, needsRetry(post, stage)) : badge;
    }

    /**
     * Whether the reviewer can run this stage again from what is stored on the post: a tracked player draft that is
     * pending review and not being prepared, where the stage applies. The retry itself checks the settings too,
     * like whether the LLM is on.
     */
    public static boolean canRetry(Post post, RetryStage stage) {
        if (post.getPlayer() == null || post.getPlayerMatchPerformanceStats() == null || post.getEditorStatus() == null
                || !DraftStatus.PENDING_REVIEW.equals(post.getDraftStatus()) || post.isPostedStatus() || isProcessing(post)) {
            return false;
        }
        return switch (stage) {
            case EDITOR -> true;
            // Only standout picks have a photo stage to run again
            case PHOTO -> isOneOf(post.getPhotoStatus(), StageStatus.DONE, StageStatus.FALLBACK, StageStatus.FAILED)
                    && !post.getFeaturedStats().isEmpty();
            case CAPTION -> post.getCaptionStatus() != null
                    && !(post.getCaptionStatus() == StageStatus.SKIPPED && startsWith(post.getCaptionNote(), "LLM is off"));
            case QA -> post.getQaStatus() != null
                    && !(post.getQaStatus() == StageStatus.SKIPPED && (startsWith(post.getQaNote(), "LLM is off")
                    || startsWith(post.getQaNote(), "vision is off") || startsWith(post.getQaNote(), "no images")));
            case FAILED -> !failedStages(post).isEmpty();
        };
    }

    /**
     * Whether the stage failed or fell back, including a photo whose jersey and name cross-check failed.
     */
    public static boolean needsRetry(Post post, RetryStage stage) {
        return switch (stage) {
            case EDITOR -> isOneOf(post.getEditorStatus(), StageStatus.FAILED, StageStatus.FALLBACK);
            case PHOTO -> isOneOf(post.getPhotoStatus(), StageStatus.FAILED, StageStatus.FALLBACK)
                    || (post.getPhotoMatchNotes() != null && post.getPhotoMatchNotes().contains("cross-check failed"));
            case CAPTION -> isOneOf(post.getCaptionStatus(), StageStatus.FAILED, StageStatus.FALLBACK);
            case QA -> post.getQaStatus() == StageStatus.FAILED;
            case FAILED -> false;
        };
    }

    /**
     * The stages "Retry failed stages" starts from, in order. An editor that failed comes alone, because running it
     * again runs every stage after it. Otherwise each photo or caption stage that failed, then QA when it failed or
     * when anything before it runs again, since QA checks the image and caption.
     */
    public static List<RetryStage> failedStages(Post post) {
        List<RetryStage> stages = new ArrayList<>();
        if (needsRetry(post, RetryStage.EDITOR)) {
            stages.add(RetryStage.EDITOR);
            return stages;
        }
        for (RetryStage stage : List.of(RetryStage.PHOTO, RetryStage.CAPTION)) {
            if (needsRetry(post, stage) && canRetry(post, stage)) {
                stages.add(stage);
            }
        }
        if ((needsRetry(post, RetryStage.QA) || !stages.isEmpty()) && canRetry(post, RetryStage.QA)) {
            stages.add(RetryStage.QA);
        }
        return stages;
    }

    private static boolean isOneOf(StageStatus status, StageStatus... statuses) {
        for (StageStatus candidate : statuses) {
            if (candidate == status) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWith(String note, String prefix) {
        return note != null && note.startsWith(prefix);
    }

    public static StageBadge draftState(Post post) {
        List<StageBadge> badges = badges(post);
        if (isProcessing(post)) {
            long finished = badges.stream().filter(b -> b.tone() != Tone.PENDING && b.tone() != Tone.RUNNING).count();
            return new StageBadge("Draft", "Processing " + finished + "/" + badges.size(), Tone.RUNNING,
                    "Waiting for " + waitingFor(post));
        }
        boolean attention = badges.stream().anyMatch(b -> b.tone() == Tone.WARN || b.tone() == Tone.ERROR);
        if (attention) {
            return new StageBadge("Draft", "Needs attention", Tone.WARN, null);
        }
        boolean tracked = post.getEditorStatus() != null || post.getPhotoStatus() != null
                || post.getCaptionStatus() != null || post.getQaStatus() != null;
        return tracked
                ? new StageBadge("Draft", "Ready", Tone.OK, null)
                : new StageBadge("Draft", "Not tracked", Tone.MUTED, "Draft made before stages were tracked");
    }

    static StageBadge editor(Post post) {
        StageStatus status = post.getEditorStatus();
        String note = post.getEditorNote();
        if (status == null) {
            String reason = post.getLlmReason();
            if (reason == null) {
                return notTracked(EDITOR);
            }
            if (reason.startsWith("Skipped by editor")) {
                return new StageBadge(EDITOR, "Left out", Tone.MUTED, null);
            }
            return reason.startsWith("Rule-based")
                    ? new StageBadge(EDITOR, "Rules", Tone.MUTED, null)
                    : new StageBadge(EDITOR, "LLM pick", Tone.OK, null);
        }
        return switch (status) {
            case DONE -> DraftStatus.REJECTED.equals(post.getDraftStatus()) && post.getLlmReason() != null
                    && post.getLlmReason().startsWith("Skipped by editor")
                    ? new StageBadge(EDITOR, "Left out", Tone.MUTED, note)
                    : new StageBadge(EDITOR, "LLM pick", Tone.OK, note);
            case FALLBACK -> new StageBadge(EDITOR, "Rules", Tone.WARN, note);
            case SKIPPED -> new StageBadge(EDITOR, "Rules", Tone.MUTED, note);
            default -> common(EDITOR, status, note);
        };
    }

    static StageBadge photo(Post post) {
        StageStatus status = post.getPhotoStatus();
        String note = post.getPhotoNote();
        if (status == null) {
            return post.getPhotoSourceUrl() != null ? photoOutcome(post, null) : notTracked(PHOTO);
        }
        return switch (status) {
            case DONE -> photoOutcome(post, note);
            case FALLBACK -> new StageBadge(PHOTO, "Base image", Tone.WARN, note);
            case SKIPPED -> new StageBadge(PHOTO, "Not used", Tone.MUTED, note);
            default -> common(PHOTO, status, note);
        };
    }

    private static StageBadge photoOutcome(Post post, String note) {
        if (post.getPhotoSourceUrl() != null) {
            List<String> matchNotes = post.getPhotoMatchNoteList();
            String detail = note;
            if (!matchNotes.isEmpty()) {
                detail = (note != null ? note + ". " : "") + String.join("; ", matchNotes);
            }
            Double confidence = post.getPhotoMatchConfidence();
            if (Boolean.TRUE.equals(post.getPhotoMatchFlagged())) {
                return new StageBadge(PHOTO, ("Check player " + format(confidence)).strip(), Tone.WARN, detail);
            }
            if (Boolean.FALSE.equals(post.getPhotoMatchFlagged()) && confidence != null) {
                return new StageBadge(PHOTO, "Match " + format(confidence), Tone.OK, detail);
            }
            return new StageBadge(PHOTO, "Photo found", Tone.OK, detail);
        }
        if (PostType.STANDOUT_STATS_POST.equals(post.getPostType())) {
            return new StageBadge(PHOTO, "Base image", Tone.OK, note);
        }
        return new StageBadge(PHOTO, "No standout image", Tone.WARN, note);
    }

    static StageBadge caption(Post post) {
        StageStatus status = post.getCaptionStatus();
        String note = post.getCaptionNote();
        if (status == null) {
            if (CaptionSource.LLM.equals(post.getCaptionSource())) {
                return new StageBadge(CAPTION, "LLM", Tone.OK, null);
            }
            return CaptionSource.TEMPLATE.equals(post.getCaptionSource())
                    ? new StageBadge(CAPTION, "Template", Tone.MUTED, null)
                    : notTracked(CAPTION);
        }
        return switch (status) {
            case DONE -> new StageBadge(CAPTION, "LLM", Tone.OK, note);
            case FALLBACK -> new StageBadge(CAPTION, "Template", Tone.WARN, note);
            case SKIPPED -> new StageBadge(CAPTION, "Template", Tone.MUTED, note);
            default -> common(CAPTION, status, note);
        };
    }

    static StageBadge qa(Post post) {
        StageStatus status = post.getQaStatus();
        String note = post.getQaNote();
        if (status == null) {
            return post.getQaPassed() != null ? qaOutcome(post, null) : notTracked(QA);
        }
        return switch (status) {
            case DONE -> qaOutcome(post, note);
            case SKIPPED -> new StageBadge(QA, "Not run", Tone.MUTED, note);
            default -> common(QA, status, note);
        };
    }

    private static StageBadge qaOutcome(Post post, String note) {
        if (Boolean.TRUE.equals(post.getQaPassed())) {
            return new StageBadge(QA, "No issues", Tone.OK, note);
        }
        int issues = post.getQaIssueList().size();
        if (Boolean.FALSE.equals(post.getQaPassed())) {
            String text = issues == 0 ? "Not passed" : issues + (issues == 1 ? " warning" : " warnings");
            return new StageBadge(QA, text, Tone.WARN, note);
        }
        return new StageBadge(QA, "No result", Tone.ERROR, note);
    }

    /** Pending, running, failed, and fallback for stages that have none. */
    private static StageBadge common(String stage, StageStatus status, String note) {
        return switch (status) {
            case PENDING -> new StageBadge(stage, "Pending", Tone.PENDING, note);
            case RUNNING -> new StageBadge(stage, "Running", Tone.RUNNING, note);
            case FAILED -> new StageBadge(stage, "Failed", Tone.ERROR, note);
            default -> new StageBadge(stage, "Fallback", Tone.WARN, note);
        };
    }

    private static StageBadge notTracked(String stage) {
        return new StageBadge(stage, "Not tracked", Tone.MUTED, null);
    }

    private static boolean unfinished(StageStatus status) {
        return status != null && status.isUnfinished();
    }

    private static String format(Double confidence) {
        return confidence == null ? "" : String.format(Locale.ROOT, "%.2f", confidence);
    }
}
