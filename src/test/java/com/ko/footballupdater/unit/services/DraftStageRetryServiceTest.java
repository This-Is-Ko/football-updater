package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.llm.CaptionAgent;
import com.ko.footballupdater.llm.EditorAgent;
import com.ko.footballupdater.llm.LlmClient;
import com.ko.footballupdater.llm.models.EditorPostType;
import com.ko.footballupdater.llm.models.EditorResult;
import com.ko.footballupdater.llm.models.ValidatedEditorDecision;
import com.ko.footballupdater.models.CaptionSource;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.PostType;
import com.ko.footballupdater.models.RetryStage;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.services.DraftStageRetryService;
import com.ko.footballupdater.services.PostDraftService;
import com.ko.footballupdater.services.PostDraftService.StandoutImageResult;
import com.ko.footballupdater.services.PostService;
import com.ko.footballupdater.unit.llm.LlmTestData;
import com.ko.footballupdater.utils.OpenEntityManagerRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class DraftStageRetryServiceTest {

    @InjectMocks
    private DraftStageRetryService service;

    @Mock
    private PostService postService;
    @Mock
    private PostRepository postRepository;
    @Mock
    private PostDraftService postDraftService;
    @Mock
    private EditorAgent editorAgent;
    @Mock
    private CaptionAgent captionAgent;
    @Mock
    private LlmClient llmClient;
    @Mock
    private ImageGeneratorProperties imageGeneratorProperties;
    @Mock
    private OpenEntityManagerRunner openEntityManagerRunner;

    private Post post;
    private final List<Runnable> queued = new ArrayList<>();

    @BeforeEach
    public void setup() throws Exception {
        MockitoAnnotations.openMocks(this);
        // Retries run when the test says so, to check what the draft looks like while queued
        ReflectionTestUtils.invokeMethod(service, "setExecutor", (Executor) queued::add);
        when(openEntityManagerRunner.run(any())).thenAnswer(inv -> ((OpenEntityManagerRunner.Work<?>) inv.getArgument(0)).run());
        when(llmClient.isEnabled()).thenReturn(true);
        when(imageGeneratorProperties.isEnabled()).thenReturn(true);
        when(captionAgent.loadKnownNames()).thenReturn(Set.of("Jamie Rivers"));

        post = LlmTestData.post(7, "Jamie Rivers");
        post.setDraftStatus(DraftStatus.PENDING_REVIEW);
        post.setFeaturedStats(new ArrayList<>(List.of("goals")));
        post.setImagesUrls(new ArrayList<>(List.of("https://s3/stats1.jpg")));
        post.setCaption("Template caption");
        post.setCaptionSource(CaptionSource.TEMPLATE);
        post.setLlmReason("Rule-based highlights: goals");
        post.setEditorStage(StageStatus.FALLBACK, "LLM call failed: LLM request failed with status 502: , rule-based pick");
        post.setPhotoStage(StageStatus.SKIPPED, "not a standout pick");
        post.setCaptionStage(StageStatus.FALLBACK, "LLM call failed: LLM request failed with status 502:");
        post.setQaStage(StageStatus.FAILED, "QA call failed: LLM request failed with status 502");
        when(postService.getPostById(7)).thenReturn(post);

        // Stage methods behave like the real ones as far as the stage status goes
        doAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setQaStage(StageStatus.DONE, null);
            return null;
        }).when(postDraftService).runQaStage(any());
        doAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setCaption("LLM caption");
            p.setCaptionSource(CaptionSource.LLM);
            p.setCaptionStage(StageStatus.DONE, null);
            return null;
        }).when(postDraftService).runCaptionStage(any(), any(), any());
    }

    private void runQueued() {
        List<Runnable> toRun = new ArrayList<>(queued);
        queued.clear();
        toRun.forEach(Runnable::run);
    }

    private void givenEditorDecision(ValidatedEditorDecision decision) {
        Map<Integer, ValidatedEditorDecision> decisions = new HashMap<>();
        if (decision != null) {
            decisions.put(decision.postId(), decision);
        }
        when(editorAgent.decide(anyList(), anyList())).thenReturn(new EditorResult(decisions, List.of()));
        when(postDraftService.contextPostsFor(anyList())).thenReturn(List.of());
    }

    private void allDone() {
        post.setEditorStage(StageStatus.DONE, null);
        post.setPhotoStage(StageStatus.SKIPPED, "not a standout pick");
        post.setCaptionStage(StageStatus.DONE, null);
        post.setQaStage(StageStatus.DONE, null);
    }

    @Test
    public void caption_marksStagesRunsCaptionThenQa_andClearsServerPause() {
        allDone();
        post.setCaptionStage(StageStatus.FALLBACK, "LLM call failed");

        List<RetryStage> stages = service.startRetry(7, RetryStage.CAPTION);

        assertEquals(List.of(RetryStage.CAPTION, RetryStage.QA), stages);
        assertEquals(StageStatus.RUNNING, post.getCaptionStatus());
        assertEquals(StageStatus.PENDING, post.getQaStatus());
        assertTrue(post.isProcessing());
        verify(postRepository).save(post);
        verify(llmClient).clearUnavailable();

        runQueued();

        InOrder order = inOrder(postDraftService);
        order.verify(postDraftService).runCaptionStage(post, List.of("goals"), Set.of("Jamie Rivers"));
        order.verify(postDraftService).runQaStage(post);
        assertEquals("LLM caption", post.getCaption());
        assertFalse(post.isProcessing());
        verify(editorAgent, never()).decide(anyList(), anyList());
    }

    @Test
    public void qa_runsOnlyQa() {
        allDone();
        post.setQaStage(StageStatus.FAILED, "QA call failed");

        assertEquals(List.of(RetryStage.QA), service.startRetry(7, RetryStage.QA));
        runQueued();

        verify(postDraftService).runQaStage(post);
        verify(postDraftService, never()).runCaptionStage(any(), any(), any());
        assertEquals(StageStatus.DONE, post.getQaStatus());
    }

    @Test
    public void captionRedoFails_keepsThePreviousLlmCaption() {
        allDone();
        post.setCaption("Earlier LLM caption");
        post.setCaptionSource(CaptionSource.LLM);
        doAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setCaption("Template caption");
            p.setCaptionSource(CaptionSource.TEMPLATE);
            p.setCaptionStage(StageStatus.FALLBACK, "LLM call failed: 502");
            return null;
        }).when(postDraftService).runCaptionStage(any(), any(), any());

        service.startRetry(7, RetryStage.CAPTION);
        runQueued();

        assertEquals("Earlier LLM caption", post.getCaption());
        assertEquals(CaptionSource.LLM, post.getCaptionSource());
        assertEquals(StageStatus.DONE, post.getCaptionStatus());
        assertTrue(post.getCaptionNote().contains("kept the previous caption"), post.getCaptionNote());
    }

    @Test
    public void photo_newStandoutImageReplacesTheOldOne() {
        allDone();
        post.setPhotoStage(StageStatus.FAILED, "the standout image could not be generated");
        post.setImagesUrls(new ArrayList<>(List.of("https://s3/p_standout_stat_image_old.jpg", "https://s3/stats1.jpg")));
        post.setPhotoSourceName("INSTAGRAM_FEED");
        when(postDraftService.runPhotoStage(any(), any())).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            ValidatedEditorDecision decision = inv.getArgument(1);
            assertEquals(EditorPostType.STANDOUT, decision.postType());
            assertEquals(List.of("goals"), decision.featuredStats());
            List<String> urls = new ArrayList<>(p.getImagesUrls());
            urls.add(0, "https://s3/p_standout_stat_image_new.jpg");
            p.setImagesUrls(urls);
            p.setPhotoStage(StageStatus.DONE, "no photo found, used the player base image");
            return StandoutImageResult.GENERATED;
        });

        assertEquals(List.of(RetryStage.PHOTO, RetryStage.QA), service.startRetry(7, RetryStage.PHOTO));
        runQueued();

        assertEquals(List.of("https://s3/p_standout_stat_image_new.jpg", "https://s3/stats1.jpg"), post.getImagesUrls());
        // On the base image now, so the old photo's credit is gone
        assertEquals(null, post.getPhotoSourceName());
        verify(postDraftService).runQaStage(post);
    }

    @Test
    public void photo_noNewImage_keepsTheOldOne() {
        allDone();
        post.setPhotoStage(StageStatus.FAILED, "the standout image could not be generated");
        post.setImagesUrls(new ArrayList<>(List.of("https://s3/p_standout_stat_image_old.jpg", "https://s3/stats1.jpg")));
        when(postDraftService.runPhotoStage(any(), any())).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setPhotoStage(StageStatus.FAILED, "the standout image could not be generated");
            return StandoutImageResult.NOT_GENERATED;
        });

        service.startRetry(7, RetryStage.PHOTO);
        runQueued();

        assertEquals(List.of("https://s3/p_standout_stat_image_old.jpg", "https://s3/stats1.jpg"), post.getImagesUrls());
        assertTrue(post.getPhotoNote().contains("kept the previous standout image"), post.getPhotoNote());
    }

    @Test
    public void photoNotAStandoutPick_refused() {
        allDone();
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.startRetry(7, RetryStage.PHOTO));
        assertTrue(ex.getMessage().contains("doesn't apply"), ex.getMessage());
        assertTrue(queued.isEmpty());
    }

    @Test
    public void draftHeldByPhotoSearch_refusedAndLockKept() {
        allDone();
        com.ko.footballupdater.services.DraftLocks locks =
                (com.ko.footballupdater.services.DraftLocks) ReflectionTestUtils.getField(service, "draftLocks");
        locks.tryLock(7);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.startRetry(7, RetryStage.CAPTION));

        assertTrue(ex.getMessage().contains("Another action"), ex.getMessage());
        assertTrue(queued.isEmpty());
        verify(postRepository, never()).save(any());
        assertTrue(locks.isLocked(7), "the other action keeps its lock");

        locks.unlock(7);
        service.startRetry(7, RetryStage.CAPTION);
        assertFalse(locks.isLocked(7));
    }

    @Test
    public void failed_editorFellBack_runsEditorThenEveryStageAfterIt() {
        givenEditorDecision(new ValidatedEditorDecision(7, true, EditorPostType.ALL_STAT, List.of(), "Solid game", true));
        when(postDraftService.applyEditorDecision(any(), any(), any())).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setEditorStage(StageStatus.DONE, null);
            return true;
        });
        when(postDraftService.runPhotoStage(any(), any())).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setPhotoStage(StageStatus.SKIPPED, "not a standout pick");
            return null;
        });

        List<RetryStage> stages = service.startRetry(7, RetryStage.FAILED);

        assertEquals(List.of(RetryStage.EDITOR, RetryStage.PHOTO, RetryStage.CAPTION, RetryStage.QA), stages);
        assertEquals(StageStatus.RUNNING, post.getEditorStatus());
        assertEquals(StageStatus.PENDING, post.getPhotoStatus());
        runQueued();

        InOrder order = inOrder(editorAgent, postDraftService);
        order.verify(editorAgent).decide(List.of(post), List.of());
        order.verify(postDraftService).applyEditorDecision(any(), any(), any());
        order.verify(postDraftService).runPhotoStage(any(), any());
        order.verify(postDraftService).runCaptionStage(any(), any(), any());
        order.verify(postDraftService).runQaStage(post);
        assertFalse(post.isProcessing());
    }

    @Test
    public void editor_noLongerAStandout_dropsTheStandoutImage() {
        allDone();
        post.setPhotoStage(StageStatus.DONE, "photo from INSTAGRAM_FEED");
        post.setPostType(PostType.STANDOUT_STATS_POST);
        post.setPhotoSourceName("INSTAGRAM_FEED");
        post.setImagesUrls(new ArrayList<>(List.of("https://s3/p_standout_stat_image_old.jpg", "https://s3/stats1.jpg")));
        givenEditorDecision(new ValidatedEditorDecision(7, true, EditorPostType.SUMMARY_MEMBER, List.of(), "Better in a summary", true));
        when(postDraftService.applyEditorDecision(any(), any(), any())).thenReturn(true);

        service.startRetry(7, RetryStage.EDITOR);
        runQueued();

        assertEquals(List.of("https://s3/stats1.jpg"), post.getImagesUrls());
        assertEquals(PostType.ALL_STAT_POST, post.getPostType());
        assertEquals(null, post.getPhotoSourceName());
    }

    @Test
    public void editorLeavesPostOut_draftRejectedAndNothingElseRuns() {
        givenEditorDecision(new ValidatedEditorDecision(7, false, EditorPostType.ALL_STAT, List.of(), "Only 5 minutes", true));
        when(postDraftService.applyEditorDecision(any(), any(), any())).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setEditorStage(StageStatus.DONE, null);
            p.setDraftStatus(DraftStatus.REJECTED);
            p.setPhotoStage(StageStatus.SKIPPED, "left out by the editor");
            p.setCaptionStage(StageStatus.SKIPPED, "left out by the editor");
            p.setQaStage(StageStatus.SKIPPED, "left out by the editor");
            return false;
        });

        service.startRetry(7, RetryStage.EDITOR);
        runQueued();

        assertEquals(DraftStatus.REJECTED, post.getDraftStatus());
        verify(postDraftService, never()).runCaptionStage(any(), any(), any());
        verify(postDraftService, never()).runQaStage(any());
        assertFalse(post.isProcessing());
    }

    @Test
    public void editorLlmFailsAgain_keepsEarlierPickAndRestoresLaterStages() {
        givenEditorDecision(new ValidatedEditorDecision(7, true, EditorPostType.STANDOUT, List.of("goals"),
                "Rule-based highlights: goals", false, "LLM call failed: LLM server unavailable", true));

        service.startRetry(7, RetryStage.EDITOR);
        runQueued();

        verify(postDraftService, never()).applyEditorDecision(any(), any(), any());
        verify(postDraftService, never()).runCaptionStage(any(), any(), any());
        assertEquals(StageStatus.FALLBACK, post.getEditorStatus());
        assertTrue(post.getEditorNote().startsWith("retry failed: LLM call failed"), post.getEditorNote());
        // The stages queued behind the editor get back what they had
        assertEquals(StageStatus.SKIPPED, post.getPhotoStatus());
        assertEquals(StageStatus.FALLBACK, post.getCaptionStatus());
        assertEquals(StageStatus.FAILED, post.getQaStatus());
        assertFalse(post.isProcessing());
    }

    @Test
    public void failed_editorFine_runsFailedCaptionAndQa() {
        post.setEditorStage(StageStatus.DONE, null);

        assertEquals(List.of(RetryStage.CAPTION, RetryStage.QA), service.startRetry(7, RetryStage.FAILED));
    }

    @Test
    public void failed_photoCrossCheckFailed_runsPhotoAndQa() {
        allDone();
        post.setPhotoStage(StageStatus.DONE, "photo from INSTAGRAM_FEED");
        post.setPhotoMatchNotes("Face similarity 0.75 (4 reference photos)\nJersey and name cross-check failed");

        assertEquals(List.of(RetryStage.PHOTO, RetryStage.QA), service.startRetry(7, RetryStage.FAILED));
    }

    @Test
    public void failed_nothingFailed_refused() {
        allDone();
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.startRetry(7, RetryStage.FAILED));
        assertTrue(ex.getMessage().contains("nothing to retry"), ex.getMessage());
        verify(postRepository, never()).save(any());
    }

    @Test
    public void refusals() {
        // Already retrying
        service.startRetry(7, RetryStage.QA);
        post.setQaStage(StageStatus.FAILED, "x");
        assertTrue(assertThrows(IllegalStateException.class, () -> service.startRetry(7, RetryStage.QA))
                .getMessage().contains("already being retried"));
        runQueued();

        // Still being prepared
        post.setCaptionStage(StageStatus.RUNNING, null);
        assertTrue(assertThrows(IllegalStateException.class, () -> service.startRetry(7, RetryStage.QA))
                .getMessage().contains("still being prepared"));
        post.setCaptionStage(StageStatus.DONE, null);

        // LLM off
        when(llmClient.isEnabled()).thenReturn(false);
        assertTrue(assertThrows(IllegalStateException.class, () -> service.startRetry(7, RetryStage.QA))
                .getMessage().contains("LLM is off"));
        when(llmClient.isEnabled()).thenReturn(true);

        // Not pending review
        post.setDraftStatus(DraftStatus.REJECTED);
        assertThrows(IllegalStateException.class, () -> service.startRetry(7, RetryStage.QA));
        post.setDraftStatus(DraftStatus.PENDING_REVIEW);

        // Summary drafts
        post.setPlayer(null);
        assertTrue(assertThrows(IllegalStateException.class, () -> service.startRetry(7, RetryStage.QA))
                .getMessage().contains("player drafts"));
    }

    @Test
    public void unexpectedError_leavesNoStageWaiting() throws Exception {
        allDone();
        post.setCaptionStage(StageStatus.FALLBACK, "LLM call failed");
        doAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setCaptionStage(StageStatus.RUNNING, null);
            throw new IllegalStateException("boom");
        }).when(postDraftService).runCaptionStage(any(), any(), any());

        service.startRetry(7, RetryStage.CAPTION);
        runQueued();

        assertFalse(post.isProcessing());
        assertEquals(StageStatus.FAILED, post.getCaptionStatus());
        assertTrue(post.getCaptionNote().contains("boom"), post.getCaptionNote());
        // QA never started, so it keeps its earlier result
        assertEquals(StageStatus.DONE, post.getQaStatus());

        // And the post can be retried again
        doAnswer(inv -> null).when(postDraftService).runCaptionStage(any(), any(), any());
        service.startRetry(7, RetryStage.CAPTION);
    }

    @Test
    public void describe_joinsLabels() {
        assertEquals("Caption", DraftStageRetryService.describe(List.of(RetryStage.CAPTION)));
        assertEquals("Photo and Vision QA", DraftStageRetryService.describe(List.of(RetryStage.PHOTO, RetryStage.QA)));
    }
}
