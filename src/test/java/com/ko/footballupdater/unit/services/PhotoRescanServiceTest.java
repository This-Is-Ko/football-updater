package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.configuration.FaceMatchingProperties;
import com.ko.footballupdater.configuration.PhotoProperties;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.PhotoPermission;
import com.ko.footballupdater.models.PhotoTier;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.PostType;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.models.form.ImageGenParams;
import com.ko.footballupdater.models.form.StatisticEntryGenerateDto;
import com.ko.footballupdater.photo.MatchResult;
import com.ko.footballupdater.photo.PhotoCandidate;
import com.ko.footballupdater.photo.PhotoPipelineService;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.services.DraftLocks;
import com.ko.footballupdater.services.DraftReviewService;
import com.ko.footballupdater.services.PhotoRescanService;
import com.ko.footballupdater.services.PhotoRescanService.Outcome;
import com.ko.footballupdater.services.PhotoRescanService.Trigger;
import com.ko.footballupdater.services.PostService;
import com.ko.footballupdater.unit.llm.LlmTestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.Spy;
import org.springframework.test.util.ReflectionTestUtils;

import java.awt.image.BufferedImage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PhotoRescanServiceTest {

    private static final String STANDOUT_URL = "https://s3/JamieRivers_20261122_standout_stat_image_1.jpg";

    @InjectMocks
    private PhotoRescanService service;

    @Mock
    private PostRepository postRepository;

    @Mock
    private PostService postService;

    @Mock
    private DraftReviewService draftReviewService;

    @Mock
    private PhotoPipelineService photoPipelineService;

    @Spy
    private PhotoProperties photoProperties = new PhotoProperties();

    @Spy
    private FaceMatchingProperties faceMatchingProperties = new FaceMatchingProperties();

    @Spy
    private DraftLocks draftLocks = new DraftLocks();

    private Post post;
    private Instant now;
    private final DraftReviewService.StandoutStats stats = new DraftReviewService.StandoutStats(
            List.of("goals"), List.of(new StatisticEntryGenerateDto("goals", "2", true)));

    @BeforeEach
    public void setup() {
        MockitoAnnotations.openMocks(this);
        photoProperties.setSources(new ArrayList<>(List.of("INSTAGRAM_FEED", "MANUAL_URL")));
        photoProperties.setMatcher("FACE_SIDECAR");
        now = LlmTestData.matchDate().toInstant().plus(Duration.ofHours(6));
        ReflectionTestUtils.setField(service, "clock", Clock.fixed(now, ZoneOffset.UTC));
        post = baseImageDraft(7);
        when(postService.getPostById(7)).thenReturn(post);
        when(postRepository.findById(7)).thenReturn(Optional.of(post));
        when(draftReviewService.standoutStats(any())).thenReturn(stats);
    }

    private Post baseImageDraft(int id) {
        Post draft = LlmTestData.post(id, "Jamie Rivers");
        draft.setDraftStatus(DraftStatus.PENDING_REVIEW);
        draft.setPostType(PostType.STANDOUT_STATS_POST);
        draft.setImagesUrls(new ArrayList<>(List.of(STANDOUT_URL, "https://s3/stats1.jpg")));
        draft.setFeaturedStats(List.of("goals"));
        draft.setDateGenerated(Date.from(now.minus(Duration.ofHours(1))));
        draft.setEditorStage(StageStatus.DONE, null);
        draft.setPhotoStage(StageStatus.DONE, "no photo found, used the player base image");
        draft.setCaptionStage(StageStatus.DONE, null);
        draft.setQaStage(StageStatus.DONE, null);
        draft.setLlmReason("Two goals (standout image uses the player standout base image) Photo search: INSTAGRAM_FEED: 0 candidate photos.");
        return draft;
    }

    private static PhotoCandidate candidate(String url, PhotoPermission permission) {
        return new PhotoCandidate(url, "INSTAGRAM_FEED", "📸 @northfieldfc", null, null, permission,
                "https://www.instagram.com/p/abc/", "northfieldfc");
    }

    private static PhotoPipelineService.SelectedPhoto selected(PhotoCandidate candidate, double confidence) {
        return new PhotoPipelineService.SelectedPhoto(candidate, new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB),
                new ImageGenParams(), new MatchResult(confidence, true, List.of("Face similarity")));
    }

    /**
     * Stubs the search and keeps the filter the service passed, so tests can ask it about candidates.
     */
    private AtomicReference<PhotoPipelineService.CandidateFilter> searchReturns(Optional<PhotoPipelineService.SelectedPhoto> photo) {
        AtomicReference<PhotoPipelineService.CandidateFilter> filter = new AtomicReference<>();
        when(photoPipelineService.searchAutomaticPhoto(eq(post), any())).thenAnswer(invocation -> {
            filter.set(invocation.getArgument(1));
            assertEquals(StageStatus.RUNNING, post.getPhotoStatus(), "the stage shows the search while it runs");
            return new PhotoPipelineService.AutomaticPhotoSearch(photo, List.of("INSTAGRAM_FEED: 3 candidate photos"));
        });
        return filter;
    }

    @Test
    public void isUpgrade_followsTiers() {
        double gain = 0.05;
        assertTrue(PhotoRescanService.isUpgrade(PhotoTier.NONE, null, PhotoTier.FLAGGED, 0.35, Trigger.SCHEDULED, gain));
        assertTrue(PhotoRescanService.isUpgrade(PhotoTier.BASE_IMAGE, null, PhotoTier.FLAGGED, 0.35, Trigger.SCHEDULED, gain));
        assertTrue(PhotoRescanService.isUpgrade(PhotoTier.FLAGGED, 0.35, PhotoTier.CONFIDENT, 0.5, Trigger.SCHEDULED, gain));
        // Same tier needs a clearly higher confidence
        assertFalse(PhotoRescanService.isUpgrade(PhotoTier.FLAGGED, 0.35, PhotoTier.FLAGGED, 0.38, Trigger.SCHEDULED, gain));
        assertTrue(PhotoRescanService.isUpgrade(PhotoTier.FLAGGED, 0.35, PhotoTier.FLAGGED, 0.41, Trigger.SCHEDULED, gain));
        assertFalse(PhotoRescanService.isUpgrade(PhotoTier.CONFIDENT, 0.6, PhotoTier.FLAGGED, 0.44, Trigger.BUTTON, gain));
        // Never worse
        assertFalse(PhotoRescanService.isUpgrade(PhotoTier.CONFIDENT, 0.6, PhotoTier.CONFIDENT, 0.6, Trigger.BUTTON, gain));
        // A reviewer's photo is only replaced from the button, by a confident match
        assertFalse(PhotoRescanService.isUpgrade(PhotoTier.MANUAL, 0.0, PhotoTier.CONFIDENT, 0.9, Trigger.SCHEDULED, gain));
        assertFalse(PhotoRescanService.isUpgrade(PhotoTier.MANUAL, 0.0, PhotoTier.FLAGGED, 0.4, Trigger.BUTTON, gain));
        assertTrue(PhotoRescanService.isUpgrade(PhotoTier.MANUAL, 0.0, PhotoTier.CONFIDENT, 0.9, Trigger.BUTTON, gain));
    }

    @Test
    public void rescan_baseImageDraft_betterPhoto_redrawsAndRecords() throws Exception {
        PhotoPipelineService.SelectedPhoto photo = selected(candidate("https://cdn.example/p1.jpg", PhotoPermission.OFFICIAL), 0.40);
        searchReturns(Optional.of(photo));

        PhotoRescanService.RescanResult result = service.rescan(7, Trigger.SCHEDULED);

        assertEquals(Outcome.UPGRADED, result.outcome(), result.message());
        verify(draftReviewService).regenerateStandout(post, stats, photo);
        assertEquals(Date.from(now), post.getPhotoUpgradedAt());
        assertEquals(1, post.getPhotoRescanCount());
        assertEquals(Date.from(now), post.getPhotoLastRescanAt());
        assertEquals(StageStatus.DONE, post.getPhotoStatus());
        assertTrue(post.getPhotoNote().contains("@northfieldfc"), post.getPhotoNote());
        assertTrue(post.getPhotoNote().contains("the player base image"), post.getPhotoNote());
        // The old note on which image the standout uses is replaced
        assertEquals("Two goals (standout image uses a photo from @northfieldfc, found by a later search)", post.getLlmReason());
        assertFalse(draftLocks.isLocked(7));
    }

    @Test
    public void rescan_noBetterPhoto_restoresStageAndKeepsNotes() throws Exception {
        searchReturns(Optional.empty());

        PhotoRescanService.RescanResult result = service.rescan(7, Trigger.SCHEDULED);

        assertEquals(Outcome.NO_BETTER, result.outcome());
        verify(draftReviewService, never()).regenerateStandout(any(), any(), any());
        assertEquals(StageStatus.DONE, post.getPhotoStatus());
        assertEquals("no photo found, used the player base image", post.getPhotoNote());
        assertNull(post.getPhotoUpgradedAt());
        assertEquals(1, post.getPhotoRescanCount());
        List<String> notes = post.getPhotoSearchNoteList();
        assertEquals(2, notes.size(), notes.toString());
        assertTrue(notes.get(0).startsWith("searched again "), notes.get(0));
        assertEquals("INSTAGRAM_FEED: 3 candidate photos", notes.get(1));
        assertTrue(post.getLlmReasonSummary().contains("player standout base image"));
    }

    /**
     * Stubs the search to hand the service's filter to the given checks while the search runs.
     */
    private void searchRuns(java.util.function.Consumer<PhotoPipelineService.CandidateFilter> checks) {
        when(photoPipelineService.searchAutomaticPhoto(eq(post), any())).thenAnswer(invocation -> {
            checks.accept(invocation.getArgument(1));
            return new PhotoPipelineService.AutomaticPhotoSearch(Optional.empty(), List.of());
        });
    }

    @Test
    public void filter_skipsCurrentPhotoAndRemembersRejections() {
        post.setPhotoSourceUrl("https://cdn.example/current.jpg?sig=1");
        post.setPhotoSourceName("INSTAGRAM_FEED");
        post.setPhotoMatchFlagged(true);
        post.setPhotoMatchConfidence(0.35);
        PhotoCandidate noFace = candidate("https://cdn.example/crowd.jpg", PhotoPermission.OFFICIAL);
        PhotoCandidate sidecarDown = candidate("https://cdn.example/later.jpg", PhotoPermission.OFFICIAL);
        PhotoCandidate weaker = candidate("https://cdn.example/weaker.jpg", PhotoPermission.OFFICIAL);
        PhotoCandidate better = candidate("https://cdn.example/better.jpg", PhotoPermission.OFFICIAL);

        searchRuns(filter -> {
            // Same file with a new signature is the current photo
            assertFalse(filter.shouldTry(candidate("https://cdn.example/current.jpg?sig=2", PhotoPermission.OFFICIAL)));
            assertTrue(filter.shouldTry(noFace));
            filter.matcherRejected(noFace, MatchResult.fail("No face found"));
            filter.matcherRejected(sidecarDown, MatchResult.failRetryable("Face matcher unavailable, photo skipped"));
            assertNotNull(filter.rejectReason(weaker, new MatchResult(0.37, true, List.of())));
            assertNull(filter.rejectReason(better, new MatchResult(0.5, true, List.of())));
        });
        service.rescan(7, Trigger.SCHEDULED);

        searchRuns(filter -> {
            assertFalse(filter.shouldTry(noFace), "turned down by the matcher");
            assertFalse(filter.shouldTry(weaker), "not better than the current photo");
            assertTrue(filter.shouldTry(sidecarDown), "never really checked");
            assertTrue(filter.shouldTry(better));
        });
        assertEquals(Outcome.NO_BETTER, service.rescan(7, Trigger.BUTTON).outcome());
        assertEquals(2, post.getPhotoRescanCount());
    }

    @Test
    public void filter_askFirstPhoto_onlyUsedFromTheButton() {
        PhotoCandidate fanPhoto = candidate("https://cdn.example/fan.jpg", PhotoPermission.ASK_FIRST);
        MatchResult match = new MatchResult(0.6, true, List.of());

        searchRuns(filter -> {
            String reason = filter.rejectReason(fanPhoto, match);
            assertNotNull(reason);
            assertTrue(reason.contains("permission"), reason);
        });
        service.rescan(7, Trigger.SCHEDULED);

        // Remembered for the schedule only
        searchRuns(filter -> assertFalse(filter.shouldTry(fanPhoto)));
        service.rescan(7, Trigger.SCHEDULED);
        searchRuns(filter -> {
            assertTrue(filter.shouldTry(fanPhoto));
            assertNull(filter.rejectReason(fanPhoto, match));
        });
        service.rescan(7, Trigger.BUTTON);
        verify(photoPipelineService, times(3)).searchAutomaticPhoto(eq(post), any());
    }

    @Test
    public void scheduled_skipsGoodPhotosAndOldDrafts_buttonDoesNot() {
        post.setPhotoSourceUrl("https://cdn.example/current.jpg");
        post.setPhotoSourceName("INSTAGRAM_FEED");
        post.setPhotoMatchFlagged(false);
        assertNotNull(service.ineligibleReason(post, Trigger.SCHEDULED, now));
        assertNull(service.ineligibleReason(post, Trigger.BUTTON, now));

        post.setPhotoSourceName("MANUAL_URL");
        assertNotNull(service.ineligibleReason(post, Trigger.SCHEDULED, now));

        Post old = baseImageDraft(8);
        assertNull(service.ineligibleReason(old, Trigger.SCHEDULED, now));
        assertNotNull(service.ineligibleReason(old, Trigger.SCHEDULED, now.plus(Duration.ofHours(36))), "past maxHours");
        old.setDateGenerated(Date.from(now.plus(Duration.ofDays(10))));
        assertNotNull(service.ineligibleReason(old, Trigger.SCHEDULED, now.plus(Duration.ofDays(6))), "past the match window");

        Post notStandout = baseImageDraft(9);
        notStandout.setPhotoStage(StageStatus.SKIPPED, "not a standout pick");
        assertNotNull(service.ineligibleReason(notStandout, Trigger.SCHEDULED, now));
    }

    @Test
    public void ineligible_whenProcessingOrNoMatcher() {
        post.setQaStage(StageStatus.RUNNING, null);
        assertNotNull(service.ineligibleReason(post, Trigger.BUTTON, now));
        post.setQaStage(StageStatus.DONE, null);

        photoProperties.setMatcher("NOOP");
        assertNotNull(service.ineligibleReason(post, Trigger.BUTTON, now));
        assertFalse(service.isAvailable());
        photoProperties.setMatcher("FACE_SIDECAR");
        photoProperties.setSources(new ArrayList<>(List.of("MANUAL_URL")));
        assertNotNull(service.ineligibleReason(post, Trigger.BUTTON, now));
    }

    @Test
    public void rescan_draftRejectedDuringSearch_nothingReplaced() throws Exception {
        PhotoPipelineService.SelectedPhoto photo = selected(candidate("https://cdn.example/p1.jpg", PhotoPermission.OFFICIAL), 0.5);
        when(photoPipelineService.searchAutomaticPhoto(eq(post), any())).thenAnswer(invocation -> {
            post.setDraftStatus(DraftStatus.REJECTED);
            return new PhotoPipelineService.AutomaticPhotoSearch(Optional.of(photo), List.of());
        });

        PhotoRescanService.RescanResult result = service.rescan(7, Trigger.SCHEDULED);

        assertEquals(Outcome.NOT_ELIGIBLE, result.outcome());
        verify(draftReviewService, never()).regenerateStandout(any(), any(), any());
        assertEquals(StageStatus.DONE, post.getPhotoStatus(), "the running stage is put back");
    }

    @Test
    public void rescan_searchThrows_stageRestoredAndFailed() throws Exception {
        when(photoPipelineService.searchAutomaticPhoto(eq(post), any())).thenThrow(new RuntimeException("Instagram down"));

        PhotoRescanService.RescanResult result = service.rescan(7, Trigger.SCHEDULED);

        assertEquals(Outcome.FAILED, result.outcome());
        assertEquals(StageStatus.DONE, post.getPhotoStatus());
        assertEquals(1, post.getPhotoRescanCount());
        assertFalse(draftLocks.isLocked(7));
    }

    @Test
    public void rescan_draftBusy_doesNothing() {
        draftLocks.tryLock(7);

        PhotoRescanService.RescanResult result = service.rescan(7, Trigger.BUTTON);

        assertEquals(Outcome.NOT_ELIGIBLE, result.outcome());
        verify(photoPipelineService, never()).searchAutomaticPhoto(any(), any());
        assertTrue(draftLocks.isLocked(7), "the other action keeps its lock");
    }

    @Test
    public void rescanPending_capsDraftsAndCarriesOnAfterAFailure() {
        photoProperties.getRescan().setMaxDraftsPerRun(2);
        Post second = baseImageDraft(8);
        Post third = baseImageDraft(9);
        Post confident = baseImageDraft(10);
        confident.setPhotoSourceUrl("https://cdn.example/good.jpg");
        confident.setPhotoSourceName("INSTAGRAM_FEED");
        confident.setPhotoMatchFlagged(false);
        when(postRepository.findByDraftStatusOrderByDateGeneratedAsc(eq(DraftStatus.PENDING_REVIEW), any()))
                .thenReturn(List.of(confident, post, second, third));
        for (Post draft : List.of(second, third)) {
            when(postService.getPostById(draft.getId())).thenReturn(draft);
            when(postRepository.findById(draft.getId())).thenReturn(Optional.of(draft));
        }
        when(photoPipelineService.searchAutomaticPhoto(eq(post), any())).thenThrow(new RuntimeException("boom"));
        when(photoPipelineService.searchAutomaticPhoto(eq(second), any()))
                .thenReturn(new PhotoPipelineService.AutomaticPhotoSearch(Optional.empty(), List.of()));

        PhotoRescanService.RunSummary summary = service.rescanPending();

        assertEquals(2, summary.searched());
        assertEquals(1, summary.failed());
        assertEquals(0, summary.upgraded());
        verify(photoPipelineService, never()).searchAutomaticPhoto(eq(confident), any());
        verify(photoPipelineService, never()).searchAutomaticPhoto(eq(third), any());
        verify(photoPipelineService, times(1)).searchAutomaticPhoto(eq(second), any());
    }

    @Test
    public void rescan_redrawFails_keepsOldImage() throws Exception {
        PhotoPipelineService.SelectedPhoto photo = selected(candidate("https://cdn.example/p1.jpg", PhotoPermission.OFFICIAL), 0.5);
        searchReturns(Optional.of(photo));
        doThrow(new RuntimeException("S3 down")).when(draftReviewService).regenerateStandout(any(), any(), any());

        PhotoRescanService.RescanResult result = service.rescan(7, Trigger.BUTTON);

        assertEquals(Outcome.FAILED, result.outcome());
        assertNull(post.getPhotoUpgradedAt());
        assertEquals(StageStatus.DONE, post.getPhotoStatus());
        assertEquals("no photo found, used the player base image", post.getPhotoNote());
    }
}
