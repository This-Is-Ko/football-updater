package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.configuration.InstagramPostProperies;
import com.ko.footballupdater.configuration.LlmProperties;
import com.ko.footballupdater.llm.CaptionAgent;
import com.ko.footballupdater.llm.EditorAgent;
import com.ko.footballupdater.llm.LlmClient;
import com.ko.footballupdater.llm.VisionQaService;
import com.ko.footballupdater.photo.PhotoCandidate;
import com.ko.footballupdater.photo.PhotoPipelineService;
import com.ko.footballupdater.photo.MatchResult;
import com.ko.footballupdater.models.form.ImageGenParams;
import java.awt.image.BufferedImage;
import java.util.Optional;
import com.ko.footballupdater.llm.models.EditorPostType;
import com.ko.footballupdater.llm.models.EditorResult;
import com.ko.footballupdater.llm.models.ValidatedEditorDecision;
import com.ko.footballupdater.llm.models.ValidatedSummaryGroup;
import com.ko.footballupdater.models.CaptionSource;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.PostType;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.models.form.StatisticEntryGenerateDto;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.services.AmazonS3Service;
import com.ko.footballupdater.services.ImageGeneratorService;
import com.ko.footballupdater.services.PostDraftService;
import com.ko.footballupdater.services.SummaryDraftService;
import com.ko.footballupdater.unit.llm.LlmTestData;
import com.ko.footballupdater.utils.PostHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PostDraftServiceTest {

    @InjectMocks
    private PostDraftService postDraftService;

    @Mock
    private EditorAgent editorAgent;
    @Mock
    private PhotoPipelineService photoPipelineService;
    @Mock
    private VisionQaService visionQaService;
    @Mock
    private CaptionAgent captionAgent;
    @Mock
    private LlmClient llmClient;
    @Mock
    private LlmProperties llmProperties;
    @Mock
    private PostRepository postRepository;
    @Mock
    private ImageGeneratorService imageGeneratorService;
    @Mock
    private AmazonS3Service amazonS3Service;
    @Mock
    private ImageGeneratorProperties imageGeneratorProperties;
    @Mock
    private InstagramPostProperies instagramPostProperies;
    @Mock
    private PostHelper postHelper;
    @Mock
    private SummaryDraftService summaryDraftService;

    private Post post1;
    private Post post2;

    @BeforeEach
    public void setup() {
        MockitoAnnotations.openMocks(this);
        when(llmProperties.getMaxPostsPerRun()).thenReturn(10);
        when(imageGeneratorProperties.isEnabled()).thenReturn(true);
        when(llmClient.isEnabled()).thenReturn(true);
        when(captionAgent.loadKnownNames()).thenReturn(Set.of("Jamie Rivers"));
        when(postHelper.generateCaptionHashtagSuffix(any(), any())).thenReturn("\n\n#tags");
        when(postRepository.findByPostedStatusOrderByDateGeneratedDesc(eq(false), any())).thenReturn(List.of());
        when(photoPipelineService.searchAutomaticPhoto(any())).thenReturn(
                PhotoPipelineService.AutomaticPhotoSearch.none("No automatic photo sources configured (PHOTO_SOURCES=NONE)"));
        post1 = LlmTestData.post(1, "Jamie Rivers");
        post1.setImagesFileNames(new ArrayList<>(List.of("stats1.jpg")));
        post2 = LlmTestData.post(2, "Casey Moor");
    }

    private void givenDecisions(ValidatedEditorDecision... decisions) {
        Map<Integer, ValidatedEditorDecision> map = new java.util.HashMap<>();
        for (ValidatedEditorDecision decision : decisions) {
            map.put(decision.postId(), decision);
        }
        when(editorAgent.decide(anyList(), anyList())).thenReturn(new EditorResult(map, List.of()));
    }

    @Test
    public void processNewPosts_standoutPick_generatesStandoutImageAndLlmCaption() throws Exception {
        givenDecisions(
                new ValidatedEditorDecision(1, true, EditorPostType.STANDOUT, List.of("goals", "assists"), "Two goals", true),
                new ValidatedEditorDecision(2, true, EditorPostType.ALL_STAT, List.of(), "Solid", true));
        when(captionAgent.generateCaption(eq(post1), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("llm caption", CaptionSource.LLM));
        when(captionAgent.generateCaption(eq(post2), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("template caption", CaptionSource.TEMPLATE));
        when(imageGeneratorService.loadPlayerStandoutBaseImage(post1)).thenReturn(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));

        postDraftService.processNewPosts(List.of(post1, post2));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<StatisticEntryGenerateDto>> statsCaptor = ArgumentCaptor.forClass(List.class);
        verify(imageGeneratorService).generateStandoutStatsImage(eq(post1), statsCaptor.capture(), isNull(), eq(false));
        assertEquals("goals", statsCaptor.getValue().get(0).getName());
        assertEquals("2", statsCaptor.getValue().get(0).getValue());
        // Singular label when the value is 1
        assertEquals("assist", statsCaptor.getValue().get(1).getName());
        verify(amazonS3Service).uploadToS3(post1, true);
        // The already uploaded stat images aren't uploaded again
        assertTrue(post1.getImagesFileNames().isEmpty());

        assertEquals(PostType.STANDOUT_STATS_POST, post1.getPostType());
        assertEquals(StageStatus.DONE, post1.getPhotoStatus());
        assertEquals("no photo found, used the player base image", post1.getPhotoNote());
        assertEquals(StageStatus.SKIPPED, post2.getPhotoStatus());
        assertEquals("not a standout pick", post2.getPhotoNote());
        assertEquals(DraftStatus.PENDING_REVIEW, post1.getDraftStatus());
        assertEquals("llm caption", post1.getCaption());
        assertEquals(CaptionSource.LLM, post1.getCaptionSource());
        assertEquals(List.of("goals", "assists"), post1.getFeaturedStats());
        assertEquals("Two goals (standout image uses the player standout base image)", post1.getLlmReasonSummary());
        assertEquals(List.of("No automatic photo sources configured (PHOTO_SOURCES=NONE)"), post1.getPhotoSearchNoteList());

        assertEquals(PostType.ALL_STAT_POST, post2.getPostType());
        assertEquals(CaptionSource.TEMPLATE, post2.getCaptionSource());
        verify(postRepository, atLeastOnce()).save(post1);
        verify(postRepository, atLeastOnce()).save(post2);
    }

    @Test
    public void processNewPosts_excludedPost_rejectedWithoutCaptionOrImage() throws Exception {
        givenDecisions(new ValidatedEditorDecision(1, false, EditorPostType.ALL_STAT, List.of(), "Only 5 minutes", true));

        postDraftService.processNewPosts(List.of(post1));

        assertEquals(DraftStatus.REJECTED, post1.getDraftStatus());
        assertTrue(post1.getLlmReason().startsWith("Skipped by editor"));
        verify(captionAgent, never()).generateCaption(any(), anyList(), anyString(), any());
        verify(imageGeneratorService, never()).generateStandoutStatsImage(any(), anyList(), any(), anyBoolean());
        verify(postRepository, atLeastOnce()).save(post1);
    }

    @Test
    public void processNewPosts_standoutImageFails_keepsAllStatTypeAndNotesReason() throws Exception {
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.STANDOUT, List.of("goals"), "Two goals", true));
        when(imageGeneratorService.loadPlayerStandoutBaseImage(post1)).thenReturn(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));
        doThrow(new Exception("unreadable base image")).when(imageGeneratorService).generateStandoutStatsImage(any(), anyList(), any(), eq(false));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("template caption", CaptionSource.TEMPLATE));

        postDraftService.processNewPosts(List.of(post1));

        assertEquals(PostType.ALL_STAT_POST, post1.getPostType());
        assertTrue(post1.getLlmReason().contains("standout image not generated"));
        assertEquals(DraftStatus.PENDING_REVIEW, post1.getDraftStatus());
        verify(postRepository, atLeastOnce()).save(post1);
    }

    @Test
    public void processNewPosts_noPhotoAndNoPlayerStandoutBase_standoutSkippedWithPhotoSearchNotes() throws Exception {
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.STANDOUT, List.of("goals"), "Two goals", true));
        when(photoPipelineService.searchAutomaticPhoto(post1)).thenReturn(new PhotoPipelineService.AutomaticPhotoSearch(Optional.empty(),
                List.of("INSTAGRAM_FEED @matildas: 25 recent posts, 0 from the match window, 0 photos", "INSTAGRAM_FEED: 0 candidate photos")));
        when(imageGeneratorService.loadPlayerStandoutBaseImage(post1)).thenThrow(new java.io.IOException("Can't read input file!"));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.TEMPLATE));

        postDraftService.processNewPosts(List.of(post1));

        // No blank standout image on the generic stat template: the post stays an all-stat post with its stat images
        verify(imageGeneratorService, never()).generateStandoutStatsImage(any(), anyList(), any(), anyBoolean());
        verify(amazonS3Service, never()).uploadToS3(any(), any());
        assertEquals(PostType.ALL_STAT_POST, post1.getPostType());
        assertEquals(List.of("stats1.jpg"), post1.getImagesFileNames());
        assertEquals(DraftStatus.PENDING_REVIEW, post1.getDraftStatus());
        assertTrue(post1.getLlmReasonSummary().contains("standout image skipped: no photo found"));
        assertEquals(List.of("INSTAGRAM_FEED @matildas: 25 recent posts, 0 from the match window, 0 photos", "INSTAGRAM_FEED: 0 candidate photos"),
                post1.getPhotoSearchNoteList());
    }

    @Test
    public void processNewPosts_llmEnabled_runsVisionQaBeforeSaving() throws Exception {
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Solid", true));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.LLM));

        postDraftService.processNewPosts(List.of(post1));

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(captionAgent, visionQaService, postRepository);
        inOrder.verify(captionAgent).generateCaption(any(), anyList(), anyString(), any());
        inOrder.verify(visionQaService).review(post1);
        inOrder.verify(postRepository).save(post1);
    }

    @Test
    public void processNewPosts_automaticPhotoFound_standoutRenderedOnPhoto() throws Exception {
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.STANDOUT, List.of("goals"), "Two goals", true));
        BufferedImage photo = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        ImageGenParams params = new ImageGenParams();
        when(photoPipelineService.searchAutomaticPhoto(post1)).thenReturn(new PhotoPipelineService.AutomaticPhotoSearch(Optional.of(new PhotoPipelineService.SelectedPhoto(
                new PhotoCandidate("https://photos.example/p.jpg", "SOME_SOURCE", "CC BY 4.0", null, null), photo, params,
                MatchResult.pass(0.9, "match"))), List.of("SOME_SOURCE: 1 candidate photos")));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.TEMPLATE));

        postDraftService.processNewPosts(List.of(post1));

        verify(imageGeneratorService).generateStandoutStatsImage(eq(post1), anyList(), eq(params), eq(false), eq(photo));
        verify(imageGeneratorService, never()).generateStandoutStatsImage(any(), anyList(), isNull(), eq(true));
        assertEquals(PostType.STANDOUT_STATS_POST, post1.getPostType());
        assertEquals("https://photos.example/p.jpg", post1.getPhotoSourceUrl());
        assertEquals("SOME_SOURCE", post1.getPhotoSourceName());
        assertEquals("CC BY 4.0", post1.getPhotoLicence());
        assertTrue(post1.getLlmReason().contains("uses a photo from SOME_SOURCE"));
        // Notes are only shown when no photo was used
        assertTrue(post1.getPhotoSearchNoteList().isEmpty());
    }

    @Test
    public void processNewPosts_askFirstInstagramPhoto_needsPermission() throws Exception {
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.STANDOUT, List.of("goals"), "Two goals", true));
        BufferedImage photo = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        when(photoPipelineService.searchAutomaticPhoto(post1)).thenReturn(new PhotoPipelineService.AutomaticPhotoSearch(Optional.of(new PhotoPipelineService.SelectedPhoto(
                new PhotoCandidate("https://cdn.example/p.jpg", "INSTAGRAM_FEED", "\uD83D\uDCF8 @fanphotos", null, null,
                        com.ko.footballupdater.models.PhotoPermission.ASK_FIRST, "https://www.instagram.com/p/x/", "fanphotos"),
                photo, new ImageGenParams(), MatchResult.pass(0.9, "match"))), List.of()));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.TEMPLATE));

        postDraftService.processNewPosts(List.of(post1));

        assertEquals(com.ko.footballupdater.models.PhotoPermissionStatus.PENDING, post1.getPhotoPermissionStatus());
        assertEquals("fanphotos", post1.getPhotoAccount());
        assertEquals("https://www.instagram.com/p/x/", post1.getPhotoPageUrl());
        assertTrue(post1.getPhotoPermissionMessage().contains("@fanphotos"));
    }

    @Test
    public void processNewPosts_llmDisabled_noCaptionCallsTemplateKept() throws Exception {
        when(llmClient.isEnabled()).thenReturn(false);
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Rule-based: no standout stats", false));

        postDraftService.processNewPosts(List.of(post1));

        verify(captionAgent, never()).generateCaption(any(), anyList(), anyString(), any());
        verify(visionQaService, never()).review(any());
        assertEquals("template caption", post1.getCaption());
        assertEquals(CaptionSource.TEMPLATE, post1.getCaptionSource());
        assertEquals(DraftStatus.PENDING_REVIEW, post1.getDraftStatus());
    }

    @Test
    public void processNewPosts_summaryGroup_notedInReason() {
        Map<Integer, ValidatedEditorDecision> map = new java.util.HashMap<>();
        map.put(1, new ValidatedEditorDecision(1, true, EditorPostType.SUMMARY_MEMBER, List.of(), "Fits a summary", true));
        when(editorAgent.decide(anyList(), anyList())).thenReturn(new EditorResult(map,
                List.of(new ValidatedSummaryGroup("Northfield", List.of(1, 3), "Same team"))));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.TEMPLATE));

        postDraftService.processNewPosts(List.of(post1));

        assertTrue(post1.getLlmReason().contains("suggested for a summary post"));
        assertTrue(post1.getLlmReason().contains("Summary group suggestion 'Northfield': posts 1, 3"));
    }

    private static String stages(Post post) {
        return post.getEditorStatus() + "/" + post.getPhotoStatus() + "/" + post.getCaptionStatus() + "/" + post.getQaStatus();
    }

    @Test
    public void processNewPosts_savesStagesPendingFirstThenEachStageAsItRuns() {
        List<String> saved = new ArrayList<>();
        doAnswer(invocation -> {
            saved.add(stages(invocation.getArgument(0)));
            return invocation.getArgument(0);
        }).when(postRepository).save(any());
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Solid", true));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("llm caption", CaptionSource.LLM));
        doAnswer(invocation -> {
            Post post = invocation.getArgument(0);
            post.setQaPassed(true);
            post.setQaStage(StageStatus.DONE, null);
            return null;
        }).when(visionQaService).review(any());

        postDraftService.processNewPosts(List.of(post1));

        // Visible in the queue before the editor answers, with nothing done yet
        assertEquals("RUNNING/PENDING/PENDING/PENDING", saved.get(0));
        assertEquals(DraftStatus.PENDING_REVIEW, post1.getDraftStatus());
        assertTrue(saved.contains("DONE/SKIPPED/RUNNING/PENDING"), saved.toString());
        assertTrue(saved.contains("DONE/SKIPPED/DONE/RUNNING"), saved.toString());
        assertEquals("DONE/SKIPPED/DONE/DONE", saved.get(saved.size() - 1));
        assertFalse(post1.isProcessing());
        assertEquals("Ready", post1.getDraftStateBadge().text());
    }

    @Test
    public void processNewPosts_llmDisabled_stagesSkippedWithReason() {
        when(llmClient.isEnabled()).thenReturn(false);
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Rule-based: no standout stats",
                false, "LLM is off", false));

        postDraftService.processNewPosts(List.of(post1));

        assertEquals(StageStatus.SKIPPED, post1.getEditorStatus());
        assertEquals("LLM is off, rule-based pick", post1.getEditorNote());
        assertEquals(StageStatus.SKIPPED, post1.getCaptionStatus());
        assertEquals("LLM is off", post1.getCaptionNote());
        assertEquals(StageStatus.SKIPPED, post1.getQaStatus());
        assertEquals("LLM is off", post1.getQaNote());
        assertFalse(post1.isProcessing());
    }

    @Test
    public void processNewPosts_editorLlmFailed_editorShownAsFallback() {
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Rule-based: no standout stats",
                false, "LLM call failed: timeout", true));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.LLM));

        postDraftService.processNewPosts(List.of(post1));

        assertEquals(StageStatus.FALLBACK, post1.getEditorStatus());
        assertEquals("LLM call failed: timeout, rule-based pick", post1.getEditorNote());
    }

    @Test
    public void processNewPosts_overCaptionLimit_captionSkippedWithLimit() {
        when(llmProperties.getMaxPostsPerRun()).thenReturn(1);
        givenDecisions(
                new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Solid", true),
                new ValidatedEditorDecision(2, true, EditorPostType.ALL_STAT, List.of(), "Solid", true));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.LLM));

        postDraftService.processNewPosts(List.of(post1, post2));

        assertEquals(StageStatus.DONE, post1.getCaptionStatus());
        assertEquals(StageStatus.SKIPPED, post2.getCaptionStatus());
        assertEquals("over the LLM per-run limit (1)", post2.getCaptionNote());
    }

    @Test
    public void processNewPosts_captionTemplateFallback_shownWithReason() {
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Solid", true));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(
                new CaptionAgent.CaptionResult("template caption", CaptionSource.TEMPLATE, StageStatus.FALLBACK, "LLM call failed: rate limited"));

        postDraftService.processNewPosts(List.of(post1));

        assertEquals(StageStatus.FALLBACK, post1.getCaptionStatus());
        assertEquals("LLM call failed: rate limited", post1.getCaptionNote());
    }

    @Test
    public void processNewPosts_qaLeftUnfinished_markedFailed() {
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Solid", true));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.LLM));

        postDraftService.processNewPosts(List.of(post1));

        assertEquals(StageStatus.FAILED, post1.getQaStatus());
        assertEquals("QA gave no result", post1.getQaNote());
    }

    @Test
    public void processNewPosts_stageThrows_unfinishedStagesFailedAndDraftKept() {
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Solid", true));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenThrow(new RuntimeException("boom"));

        postDraftService.processNewPosts(List.of(post1));

        assertEquals(StageStatus.DONE, post1.getEditorStatus());
        assertEquals(StageStatus.FAILED, post1.getCaptionStatus());
        assertEquals("draft preparation failed: boom", post1.getCaptionNote());
        assertEquals(StageStatus.FAILED, post1.getQaStatus());
        assertFalse(post1.isProcessing());
        assertEquals(DraftStatus.PENDING_REVIEW, post1.getDraftStatus());
        verify(postRepository, atLeastOnce()).save(post1);
    }

    @Test
    public void processNewPosts_editorThrows_allStagesFailedSoNothingWaits() {
        when(editorAgent.decide(anyList(), anyList())).thenThrow(new RuntimeException("editor down"));

        assertThrows(RuntimeException.class, () -> postDraftService.processNewPosts(List.of(post1, post2)));

        for (Post post : List.of(post1, post2)) {
            assertEquals("FAILED/FAILED/FAILED/FAILED", stages(post));
            assertEquals("draft preparation stopped early", post.getEditorNote());
            assertFalse(post.isProcessing());
        }
    }

    @Test
    public void processNewPosts_excludedPost_remainingStagesSkipped() {
        givenDecisions(new ValidatedEditorDecision(1, false, EditorPostType.ALL_STAT, List.of(), "Only 5 minutes", true));

        postDraftService.processNewPosts(List.of(post1));

        assertEquals("DONE/SKIPPED/SKIPPED/SKIPPED", stages(post1));
        assertEquals("left out by the editor", post1.getCaptionNote());
        assertEquals("Left out", post1.getStageBadges().get(0).text());
    }

    @Test
    public void processNewPosts_summaryGroups_passedOnAfterPlayerDraftsAndReturned() {
        Map<Integer, ValidatedEditorDecision> map = new java.util.HashMap<>();
        map.put(1, new ValidatedEditorDecision(1, true, EditorPostType.SUMMARY_MEMBER, List.of(), "Fits a summary", true));
        map.put(2, new ValidatedEditorDecision(2, true, EditorPostType.SUMMARY_MEMBER, List.of(), "Fits a summary", true));
        List<ValidatedSummaryGroup> groups = List.of(new ValidatedSummaryGroup("Northfield", List.of(1, 2), "Same team"));
        when(editorAgent.decide(anyList(), anyList())).thenReturn(new EditorResult(map, groups));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.TEMPLATE));
        Post summary = new Post();
        when(summaryDraftService.createDrafts(groups, List.of(post1, post2))).thenAnswer(invocation -> {
            // Player drafts are finished before the summary is built
            assertEquals(StageStatus.SKIPPED, post1.getPhotoStatus());
            assertEquals(StageStatus.DONE, post2.getEditorStatus());
            return List.of(summary);
        });

        List<Post> created = postDraftService.processNewPosts(List.of(post1, post2));

        assertEquals(List.of(summary), created);
    }

    @Test
    public void processNewPosts_summaryDraftsThrow_playerDraftsKept() {
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Solid", true));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.TEMPLATE));
        when(summaryDraftService.createDrafts(anyList(), anyList())).thenThrow(new RuntimeException("boom"));

        List<Post> created = postDraftService.processNewPosts(List.of(post1));

        assertTrue(created.isEmpty());
        assertEquals(DraftStatus.PENDING_REVIEW, post1.getDraftStatus());
    }

    @Test
    public void processNewPosts_contextLeavesOutPostsAlreadyInSummary() {
        Post linked = LlmTestData.post(3, "Robin Hale");
        linked.setSummaryPostId(50);
        Post free = LlmTestData.post(4, "Sam Lake");
        when(postRepository.findByPostedStatusOrderByDateGeneratedDesc(eq(false), any())).thenReturn(List.of(linked, free));
        givenDecisions(new ValidatedEditorDecision(1, true, EditorPostType.ALL_STAT, List.of(), "Solid", true));
        when(captionAgent.generateCaption(any(), anyList(), anyString(), any())).thenReturn(new CaptionAgent.CaptionResult("c", CaptionSource.TEMPLATE));

        postDraftService.processNewPosts(List.of(post1));

        verify(editorAgent).decide(List.of(post1), List.of(free));
    }

    @Test
    public void withPhotoReason_replacesEarlierPhotoNoteAndKeepsSummarySuggestion() {
        String reason = "Two goals (standout image skipped: no photo found and no player standout base image, add one with \"Use photo URL\")"
                + Post.PHOTO_SEARCH_MARKER + "No photo passed the matcher. Summary group suggestion 'Matchday 5': posts 1, 2";

        String updated = PostDraftService.withPhotoReason(reason, " (standout image uses the player standout base image)");

        assertEquals("Two goals (standout image uses the player standout base image) Summary group suggestion 'Matchday 5': posts 1, 2", updated);
        assertEquals("Summary group suggestion 'Matchday 5': posts 1, 2", PostDraftService.summaryNoteOf(updated));
        assertEquals("Solid (suggested for a summary post)", PostDraftService.withPhotoReason("Solid", " (suggested for a summary post)"));
        assertEquals("Solid", PostDraftService.withPhotoReason("Solid (suggested for a summary post)", ""));
    }
}
