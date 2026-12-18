package com.ko.footballupdater.unit.models;

import com.ko.footballupdater.models.CaptionSource;
import com.ko.footballupdater.models.DraftStages;
import com.ko.footballupdater.models.DraftStages.StageBadge;
import com.ko.footballupdater.models.DraftStages.Tone;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.PostType;
import com.ko.footballupdater.models.RetryStage;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.unit.llm.LlmTestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class DraftStagesTest {

    private Post post;

    @BeforeEach
    public void setup() {
        post = LlmTestData.post(1, "Jamie Rivers");
        post.setDraftStatus(DraftStatus.PENDING_REVIEW);
    }

    private StageBadge badge(String stage) {
        return post.getStageBadges().stream().filter(b -> b.stage().equals(stage)).findFirst().orElseThrow();
    }

    private void allStages(StageStatus status) {
        post.setEditorStage(status, null);
        post.setPhotoStage(status, null);
        post.setCaptionStage(status, null);
        post.setQaStage(status, null);
    }

    @Test
    public void badges_inStageOrder() {
        assertEquals(List.of("Editor", "Photo", "Caption", "Vision QA"), post.getStageBadges().stream().map(StageBadge::stage).toList());
    }

    @Test
    public void pendingAndRunning_shownAsSuchAndDraftProcessing() {
        allStages(StageStatus.PENDING);
        post.setEditorStage(StageStatus.DONE, null);
        post.setPhotoStage(StageStatus.SKIPPED, "not a standout pick");
        post.setCaptionStage(StageStatus.RUNNING, null);

        assertEquals("Running", badge("Caption").text());
        assertTrue(badge("Caption").isRunning());
        assertEquals("Pending", badge("Vision QA").text());
        assertEquals(Tone.PENDING, badge("Vision QA").tone());
        assertTrue(post.isProcessing());
        assertEquals("Caption", post.getWaitingFor());
        StageBadge state = post.getDraftStateBadge();
        assertEquals("Processing 2/4", state.text());
        assertEquals("Waiting for Caption", state.note());
    }

    @Test
    public void qaPendingIsNotShownAsNotRun() {
        allStages(StageStatus.DONE);
        post.setCaptionSource(CaptionSource.LLM);
        post.setQaStage(StageStatus.PENDING, null);

        assertEquals("Pending", badge("Vision QA").text());
        assertEquals("Vision QA", post.getWaitingFor());
    }

    @Test
    public void qaOutcomes() {
        post.setQaStage(StageStatus.DONE, null);
        post.setQaPassed(true);
        assertEquals("No issues", badge("Vision QA").text());
        assertEquals(Tone.OK, badge("Vision QA").tone());

        post.setQaPassed(false);
        post.setQaIssues("[{\"type\":\"TEXT_OVERFLOW\",\"detail\":\"cut off\"},{\"type\":\"OTHER\",\"detail\":\"x\"}]");
        assertEquals("2 warnings", badge("Vision QA").text());
        assertEquals(Tone.WARN, badge("Vision QA").tone());

        post.setQaPassed(null);
        post.setQaIssues(null);
        post.setQaStage(StageStatus.FAILED, "QA call failed: overloaded");
        assertEquals("Failed", badge("Vision QA").text());
        assertEquals(Tone.ERROR, badge("Vision QA").tone());
        assertEquals("QA call failed: overloaded", badge("Vision QA").note());

        post.setQaStage(StageStatus.SKIPPED, "vision is off");
        assertEquals("Not run", badge("Vision QA").text());
        assertEquals(Tone.MUTED, badge("Vision QA").tone());
        assertEquals("vision is off", badge("Vision QA").note());
    }

    @Test
    public void captionAndEditorOutcomes() {
        post.setCaptionStage(StageStatus.DONE, null);
        assertEquals("LLM", badge("Caption").text());
        post.setCaptionStage(StageStatus.FALLBACK, "LLM caption failed the checks twice");
        assertEquals("Template", badge("Caption").text());
        assertEquals(Tone.WARN, badge("Caption").tone());
        post.setCaptionStage(StageStatus.SKIPPED, "over the LLM per-run limit (5)");
        assertEquals(Tone.MUTED, badge("Caption").tone());

        post.setEditorStage(StageStatus.DONE, null);
        assertEquals("LLM pick", badge("Editor").text());
        post.setEditorStage(StageStatus.FALLBACK, "LLM call failed: timeout, rule-based pick");
        assertEquals("Rules", badge("Editor").text());
        assertEquals(Tone.WARN, badge("Editor").tone());
    }

    @Test
    public void photoOutcomes() {
        post.setPhotoStage(StageStatus.DONE, "photo from Wikimedia");
        post.setPhotoSourceUrl("https://example.com/photo.jpg");
        post.setPhotoMatchConfidence(0.823);
        post.setPhotoMatchFlagged(false);
        assertEquals("Match 0.82", badge("Photo").text());
        assertEquals(Tone.OK, badge("Photo").tone());
        assertEquals("photo from Wikimedia", badge("Photo").note());

        post.setPhotoMatchFlagged(true);
        post.setPhotoMatchNotes("one face\nlow similarity");
        assertEquals("Check player 0.82", badge("Photo").text());
        assertEquals(Tone.WARN, badge("Photo").tone());
        assertEquals("photo from Wikimedia. one face; low similarity", badge("Photo").note());

        post.setPhotoSourceUrl(null);
        post.setPostType(PostType.STANDOUT_STATS_POST);
        post.setPhotoStage(StageStatus.DONE, "no photo found, used the player base image");
        assertEquals("Base image", badge("Photo").text());

        post.setPostType(PostType.ALL_STAT_POST);
        assertEquals("No standout image", badge("Photo").text());
        assertEquals(Tone.WARN, badge("Photo").tone());
    }

    @Test
    public void draftState_readyOrNeedsAttention() {
        allStages(StageStatus.DONE);
        post.setPhotoStage(StageStatus.SKIPPED, "not a standout pick");
        post.setQaPassed(true);
        assertFalse(post.isProcessing());
        assertNull(post.getWaitingFor());
        assertEquals("Ready", post.getDraftStateBadge().text());

        post.setCaptionStage(StageStatus.FALLBACK, "LLM call failed");
        assertEquals("Needs attention", post.getDraftStateBadge().text());
    }

    @Test
    public void legacyDraft_derivedFromStoredResultsOrNotTracked() {
        assertEquals("Not tracked", badge("Vision QA").text());
        assertEquals("Not tracked", badge("Caption").text());
        assertFalse(post.isProcessing());
        assertEquals("Not tracked", post.getDraftStateBadge().text());

        post.setQaPassed(true);
        post.setCaptionSource(CaptionSource.LLM);
        post.setLlmReason("Rule-based highlights: goals");
        assertEquals("No issues", badge("Vision QA").text());
        assertEquals("LLM", badge("Caption").text());
        assertEquals("Rules", badge("Editor").text());
    }

    @Test
    public void note_trimmedToColumnAndBlankIsNull() {
        assertNull(DraftStages.note("  "));
        assertEquals("a b", DraftStages.note(" a\n b "));
        String longNote = "x".repeat(600);
        post.setQaStage(StageStatus.FAILED, longNote);
        assertEquals(500, post.getQaNote().length());
        assertTrue(post.getQaNote().endsWith("…"));
    }

    private void llmDown() {
        post.setFeaturedStats(new java.util.ArrayList<>(List.of("goals")));
        post.setEditorStage(StageStatus.FALLBACK, "LLM call failed: 502, rule-based pick");
        post.setPhotoStage(StageStatus.SKIPPED, "not a standout pick");
        post.setCaptionStage(StageStatus.FALLBACK, "LLM call failed: 502");
        post.setQaStage(StageStatus.FAILED, "QA call failed: 502");
    }

    @Test
    public void retry_failedAndFallbackStagesHighlighted_skippedPhotoHasNoButton() {
        llmDown();

        assertEquals(RetryStage.EDITOR, badge("Editor").retryStage());
        assertTrue(badge("Editor").isRetryHighlighted());
        assertEquals("Retry", badge("Editor").getRetryLabel());
        assertNull(badge("Photo").retryStage());
        assertTrue(badge("Caption").isRetryHighlighted());
        assertTrue(badge("Vision QA").isRetryHighlighted());
        assertTrue(post.isRetryFailedAvailable());
        assertEquals(List.of(RetryStage.EDITOR), DraftStages.failedStages(post));
    }

    @Test
    public void retry_doneStagesGetAMutedRedo() {
        post.setFeaturedStats(new java.util.ArrayList<>(List.of("goals")));
        allStages(StageStatus.DONE);

        assertEquals(RetryStage.PHOTO, badge("Photo").retryStage());
        assertFalse(badge("Photo").isRetryHighlighted());
        assertEquals("Redo", badge("Caption").getRetryLabel());
        assertFalse(post.isRetryFailedAvailable());
        assertTrue(DraftStages.failedStages(post).isEmpty());
    }

    @Test
    public void retry_photoCrossCheckFailed_highlighted() {
        post.setFeaturedStats(new java.util.ArrayList<>(List.of("goals")));
        allStages(StageStatus.DONE);
        post.setPhotoMatchNotes("Face similarity 0.75\nJersey and name cross-check failed");

        assertTrue(badge("Photo").isRetryHighlighted());
        assertEquals(List.of(RetryStage.PHOTO, RetryStage.QA), DraftStages.failedStages(post));
    }

    @Test
    public void retry_noButtons_whileProcessingRejectedUntrackedOrSkippedOnPurpose() {
        llmDown();
        post.setQaStage(StageStatus.RUNNING, null);
        assertTrue(post.getStageBadges().stream().allMatch(b -> b.retryStage() == null));
        assertFalse(post.isRetryFailedAvailable());

        llmDown();
        post.setDraftStatus(DraftStatus.REJECTED);
        assertTrue(post.getStageBadges().stream().allMatch(b -> b.retryStage() == null));

        post.setDraftStatus(DraftStatus.PENDING_REVIEW);
        post.setCaptionStage(StageStatus.SKIPPED, "LLM is off");
        post.setQaStage(StageStatus.SKIPPED, "no images to check");
        assertNull(badge("Caption").retryStage());
        assertNull(badge("Vision QA").retryStage());

        Post untracked = LlmTestData.post(2, "Casey Moor");
        untracked.setDraftStatus(DraftStatus.PENDING_REVIEW);
        assertTrue(untracked.getStageBadges().stream().allMatch(b -> b.retryStage() == null));
    }

    @Test
    public void retry_failedStages_qaAddedAfterAFailedCaption() {
        llmDown();
        post.setEditorStage(StageStatus.DONE, null);
        post.setQaStage(StageStatus.DONE, null);

        assertEquals(List.of(RetryStage.CAPTION, RetryStage.QA), DraftStages.failedStages(post));
    }
}
