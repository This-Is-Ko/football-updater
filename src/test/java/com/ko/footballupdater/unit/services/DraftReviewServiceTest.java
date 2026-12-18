package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.models.UploadDestination;
import com.ko.footballupdater.models.form.ImageUrlEntry;
import com.ko.footballupdater.models.form.UploadPostDto;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.services.DraftReviewService;
import com.ko.footballupdater.services.PostService;
import com.ko.footballupdater.services.PostDraftService;
import com.ko.footballupdater.services.PerformanceAnalysisService;
import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.llm.VisionQaService;
import com.ko.footballupdater.models.PostType;
import com.ko.footballupdater.models.form.ImageGenParams;
import com.ko.footballupdater.models.form.StatisticEntryGenerateDto;
import com.ko.footballupdater.photo.ImageFetchException;
import com.ko.footballupdater.photo.MatchResult;
import com.ko.footballupdater.photo.PhotoCandidate;
import com.ko.footballupdater.photo.PhotoPipelineService;
import java.awt.image.BufferedImage;
import com.ko.footballupdater.unit.llm.LlmTestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class DraftReviewServiceTest {

    @InjectMocks
    private DraftReviewService draftReviewService;

    @Mock
    private PostRepository postRepository;

    @Mock
    private PostService postService;

    @Mock
    private PostDraftService postDraftService;

    @Mock
    private PhotoPipelineService photoPipelineService;

    @Mock
    private VisionQaService visionQaService;

    @Mock
    private PerformanceAnalysisService performanceAnalysisService;

    @Mock
    private ImageGeneratorProperties imageGeneratorProperties;

    @Mock
    private com.ko.footballupdater.services.PhotoSourceAccountService photoSourceAccountService;

    private Post post;

    @BeforeEach
    public void setup() {
        MockitoAnnotations.openMocks(this);
        post = LlmTestData.post(7, "Jamie Rivers");
        post.setDraftStatus(DraftStatus.PENDING_REVIEW);
        post.setImagesUrls(new ArrayList<>(List.of("https://s3/standout.jpg", "https://s3/stats1.jpg", "https://s3/stats2.jpg")));
        when(postService.getPostById(7)).thenReturn(post);
    }

    @Test
    public void approve_pendingDraft_uploadsToInstagramWithImagesInCurrentOrder() throws Exception {
        draftReviewService.approve(7, "Edited caption", null);

        ArgumentCaptor<UploadPostDto> captor = ArgumentCaptor.forClass(UploadPostDto.class);
        verify(postService).uploadPost(captor.capture());
        UploadPostDto dto = captor.getValue();
        assertEquals(7, dto.getPostId());
        assertEquals("Edited caption", dto.getCaption());
        assertEquals(UploadDestination.INSTAGRAM, dto.getUploadDestination());
        assertEquals(List.of(
                new ImageUrlEntry(1, "https://s3/standout.jpg"),
                new ImageUrlEntry(2, "https://s3/stats1.jpg"),
                new ImageUrlEntry(3, "https://s3/stats2.jpg")), dto.getImageUrls());
    }

    @Test
    public void approve_standoutImageChangedSincePageOpened_refused() throws Exception {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> draftReviewService.approve(7, "c", null, "https://s3/old-standout.jpg"));

        assertTrue(ex.getMessage().contains("changed"), ex.getMessage());
        verify(postService, never()).uploadPost(any());

        draftReviewService.approve(7, "c", null, "https://s3/standout.jpg");
        verify(postService).uploadPost(any());
    }

    @Test
    public void reviewActions_whilePhotoSearchHoldsTheDraft_refused() throws Exception {
        com.ko.footballupdater.services.DraftLocks locks =
                (com.ko.footballupdater.services.DraftLocks) org.springframework.test.util.ReflectionTestUtils.getField(draftReviewService, "draftLocks");
        locks.tryLock(7);

        assertThrows(IllegalStateException.class, () -> draftReviewService.approve(7, "c", null));
        assertThrows(IllegalStateException.class, () -> draftReviewService.reject(7));
        assertThrows(IllegalStateException.class, () -> draftReviewService.usePhotoUrl(7, "https://photos.example/p.jpg", null));
        verify(postService, never()).uploadPost(any());
        verify(postRepository, never()).save(any());

        locks.unlock(7);
        draftReviewService.reject(7);
        assertEquals(DraftStatus.REJECTED, post.getDraftStatus());
    }

    @Test
    public void approve_imageCountOne_postsStandoutImageOnly() throws Exception {
        draftReviewService.approve(7, "Edited caption", 1);

        ArgumentCaptor<UploadPostDto> captor = ArgumentCaptor.forClass(UploadPostDto.class);
        verify(postService).uploadPost(captor.capture());
        assertEquals(List.of(
                new ImageUrlEntry(1, "https://s3/standout.jpg"),
                new ImageUrlEntry(0, "https://s3/stats1.jpg"),
                new ImageUrlEntry(0, "https://s3/stats2.jpg")), captor.getValue().getImageUrls());
    }

    @Test
    public void approve_imageCountTwo_postsFirstTwoImages() throws Exception {
        draftReviewService.approve(7, "Edited caption", 2);

        ArgumentCaptor<UploadPostDto> captor = ArgumentCaptor.forClass(UploadPostDto.class);
        verify(postService).uploadPost(captor.capture());
        assertEquals(List.of(
                new ImageUrlEntry(1, "https://s3/standout.jpg"),
                new ImageUrlEntry(2, "https://s3/stats1.jpg"),
                new ImageUrlEntry(0, "https://s3/stats2.jpg")), captor.getValue().getImageUrls());
    }

    @Test
    public void approve_imageCountOutOfRange_throwsWithoutUploading() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> draftReviewService.approve(7, "c", 0));
        assertThrows(IllegalArgumentException.class, () -> draftReviewService.approve(7, "c", 4));
        verify(postService, never()).uploadPost(any());
    }

    @Test
    public void isStandoutImageFirst_onlyForGeneratedStandoutImage() {
        assertEquals(false, post.isStandoutImageFirst());
        post.setImagesUrls(new ArrayList<>(List.of("https://s3/JamieRivers_2026_12_01_standout_stat_image_1.jpg", "https://s3/stats1.jpg")));
        assertTrue(post.isStandoutImageFirst());
    }

    @Test
    public void approve_blankCaption_usesStoredCaption() throws Exception {
        draftReviewService.approve(7, "  ", null);

        ArgumentCaptor<UploadPostDto> captor = ArgumentCaptor.forClass(UploadPostDto.class);
        verify(postService).uploadPost(captor.capture());
        assertEquals("template caption", captor.getValue().getCaption());
    }

    @Test
    public void approve_notPending_throwsWithoutUploading() throws Exception {
        post.setDraftStatus(DraftStatus.REJECTED);

        assertThrows(IllegalStateException.class, () -> draftReviewService.approve(7, "c", null));
        verify(postService, never()).uploadPost(any());
    }

    @Test
    public void reviewActions_whileDraftIsPrepared_refusedWithStageName() throws Exception {
        post.setEditorStage(StageStatus.DONE, null);
        post.setPhotoStage(StageStatus.SKIPPED, null);
        post.setCaptionStage(StageStatus.DONE, null);
        post.setQaStage(StageStatus.RUNNING, null);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> draftReviewService.approve(7, "c", null));
        assertTrue(ex.getMessage().contains("waiting for Vision QA"), ex.getMessage());
        assertThrows(IllegalStateException.class, () -> draftReviewService.reject(7));
        verify(postService, never()).uploadPost(any());
        assertEquals(DraftStatus.PENDING_REVIEW, post.getDraftStatus());

        // Once the stage finishes the draft can be approved
        post.setQaStage(StageStatus.FAILED, "QA call failed: overloaded");
        draftReviewService.approve(7, "c", null);
        verify(postService).uploadPost(any());
    }

    @Test
    public void approve_alreadyPosted_throwsWithoutUploading() throws Exception {
        post.setPostedStatus(true);

        assertThrows(IllegalStateException.class, () -> draftReviewService.approve(7, "c", null));
        verify(postService, never()).uploadPost(any());
    }

    @Test
    public void approve_noImages_throws() throws Exception {
        post.setImagesUrls(new ArrayList<>());

        assertThrows(IllegalStateException.class, () -> draftReviewService.approve(7, "c", null));
        verify(postService, never()).uploadPost(any());
    }

    @Test
    public void approve_uploadFails_draftStaysPending() throws Exception {
        org.mockito.Mockito.doThrow(new Exception("Instagram down")).when(postService).uploadPost(any());

        assertThrows(Exception.class, () -> draftReviewService.approve(7, "c", null));
        assertEquals(DraftStatus.PENDING_REVIEW, post.getDraftStatus());
        // A later retry isn't blocked by the in-progress guard
        assertThrows(Exception.class, () -> draftReviewService.approve(7, "c", null));
        verify(postService, org.mockito.Mockito.times(2)).uploadPost(any());
    }

    @Test
    public void approve_photoPermissionPending_throwsWithoutUploading() throws Exception {
        post.setPhotoAccount("fanphotos");
        post.setPhotoPermissionStatus(com.ko.footballupdater.models.PhotoPermissionStatus.PENDING);

        assertThrows(IllegalStateException.class, () -> draftReviewService.approve(7, "c", null));
        verify(postService, never()).uploadPost(any());
    }

    @Test
    public void approve_instagramPhoto_addsCreditOnce() throws Exception {
        post.setPhotoAccount("matildas");

        draftReviewService.approve(7, "Great game\n", null);

        ArgumentCaptor<UploadPostDto> captor = ArgumentCaptor.forClass(UploadPostDto.class);
        verify(postService).uploadPost(captor.capture());
        assertEquals("Great game\n\n\uD83D\uDCF8 @matildas", captor.getValue().getCaption());
        assertEquals("Thanks @Matildas", DraftReviewService.withPhotoCredit("Thanks @Matildas", post));
    }

    @Test
    public void grantPhotoPermission_setsOwnerAndStatus_andCanAllowAlways() {
        post.setPhotoPermissionStatus(com.ko.footballupdater.models.PhotoPermissionStatus.PENDING);

        draftReviewService.grantPhotoPermission(7, "@SomeFan", true);

        assertEquals(com.ko.footballupdater.models.PhotoPermissionStatus.GRANTED, post.getPhotoPermissionStatus());
        assertEquals("somefan", post.getPhotoAccount());
        assertEquals("\uD83D\uDCF8 @somefan", post.getPhotoLicence());
        verify(postRepository).save(post);
        verify(photoSourceAccountService).allowAlways("somefan");
    }

    @Test
    public void grantPhotoPermission_notNeeded_throws() {
        assertThrows(IllegalStateException.class, () -> draftReviewService.grantPhotoPermission(7, "@x", false));
    }

    private PhotoPipelineService.SelectedPhoto manualPhoto() {
        return new PhotoPipelineService.SelectedPhoto(new PhotoCandidate("https://photos.example/p.jpg", "MANUAL_URL", "Own photo", null, null),
                new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), new ImageGenParams(), MatchResult.pass(1.0, "manual"));
    }

    @Test
    public void usePhotoUrl_pendingStandoutDraft_replacesStandoutAndReRunsQa() throws Exception {
        when(imageGeneratorProperties.isEnabled()).thenReturn(true);
        post.setPostType(PostType.STANDOUT_STATS_POST);
        post.setImagesUrls(new ArrayList<>(List.of("https://s3/JamieRivers_20261122_standout_stat_image_1.jpg", "https://s3/stats1.jpg")));
        post.setFeaturedStats(List.of("goals"));
        List<StatisticEntryGenerateDto> stats = List.of(new StatisticEntryGenerateDto("goals", "2", true));
        when(postDraftService.selectedStats(post, List.of("goals"))).thenReturn(stats);
        PhotoPipelineService.SelectedPhoto photo = manualPhoto();
        when(photoPipelineService.prepareManualPhoto(post, "https://photos.example/p.jpg", "Own photo")).thenReturn(photo);

        draftReviewService.usePhotoUrl(7, "https://photos.example/p.jpg", "Own photo");

        // The old standout image is removed before the new one is added to the front
        assertEquals(List.of("https://s3/stats1.jpg"), post.getImagesUrls());
        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(postDraftService, visionQaService, postRepository);
        inOrder.verify(postDraftService).renderStandout(post, stats, photo);
        inOrder.verify(visionQaService).review(post);
        inOrder.verify(postRepository).save(post);
    }

    @Test
    public void usePhotoUrl_noFeaturedStats_usesRuleBasedHighlights() throws Exception {
        when(imageGeneratorProperties.isEnabled()).thenReturn(true);
        when(performanceAnalysisService.highlightStatFields(post)).thenReturn(List.of("goals", "assists"));
        when(postDraftService.selectedStats(post, List.of("goals", "assists"))).thenReturn(List.of(new StatisticEntryGenerateDto("goals", "2", true)));
        when(photoPipelineService.prepareManualPhoto(any(), any(), any())).thenReturn(manualPhoto());

        draftReviewService.usePhotoUrl(7, "https://photos.example/p.jpg", null);

        assertEquals(List.of("goals", "assists"), post.getFeaturedStats());
        verify(postRepository).save(post);
    }

    @Test
    public void usePhotoUrl_fetchFails_nothingSaved() throws Exception {
        when(imageGeneratorProperties.isEnabled()).thenReturn(true);
        post.setFeaturedStats(List.of("goals"));
        when(postDraftService.selectedStats(any(), anyList())).thenReturn(List.of(new StatisticEntryGenerateDto("goals", "2", true)));
        when(photoPipelineService.prepareManualPhoto(any(), any(), any())).thenThrow(new ImageFetchException("Image URL must use http or https"));

        assertThrows(ImageFetchException.class, () -> draftReviewService.usePhotoUrl(7, "file:///etc/passwd", null));
        verify(postDraftService, never()).renderStandout(any(), anyList(), any());
        verify(postRepository, never()).save(any());
    }

    @Test
    public void usePhotoUrl_notPending_throws() throws Exception {
        when(imageGeneratorProperties.isEnabled()).thenReturn(true);
        post.setDraftStatus(DraftStatus.APPROVED);

        assertThrows(IllegalStateException.class, () -> draftReviewService.usePhotoUrl(7, "https://photos.example/p.jpg", null));
        verify(photoPipelineService, never()).prepareManualPhoto(any(), any(), any());
    }

    @Test
    public void reject_pendingDraft_markedRejected() {
        draftReviewService.reject(7);

        assertEquals(DraftStatus.REJECTED, post.getDraftStatus());
        verify(postRepository).save(post);
    }

    @Test
    public void reject_notPending_throws() {
        post.setDraftStatus(DraftStatus.APPROVED);

        assertThrows(IllegalStateException.class, () -> draftReviewService.reject(7));
        verify(postRepository, never()).save(any());
    }

    @Test
    public void restore_rejectedDraft_backToPending() {
        post.setDraftStatus(DraftStatus.REJECTED);

        draftReviewService.restore(7);

        assertEquals(DraftStatus.PENDING_REVIEW, post.getDraftStatus());
        verify(postRepository).save(post);
    }

    private Post pendingSummary() {
        Post summary = new Post();
        summary.setId(50);
        summary.setPostType(PostType.SUMMARY_POST);
        summary.setDraftStatus(DraftStatus.PENDING_REVIEW);
        summary.setImagesUrls(new ArrayList<>(List.of("https://s3/summary1.jpg")));
        when(postService.getPostById(50)).thenReturn(summary);
        return summary;
    }

    @Test
    public void approve_summaryWithUnpostedMembers_uploads() throws Exception {
        pendingSummary();
        post.setSummaryPostId(50);
        when(postRepository.findBySummaryPostId(50)).thenReturn(List.of(post));

        draftReviewService.approve(50, "Summary caption", null);

        verify(postService).uploadPost(any());
    }

    @Test
    public void approve_summaryWithPostedMember_refusedWithoutUploading() throws Exception {
        pendingSummary();
        post.setSummaryPostId(50);
        post.setPostedStatus(true);
        when(postRepository.findBySummaryPostId(50)).thenReturn(List.of(post));

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> draftReviewService.approve(50, null, null));

        assertTrue(ex.getMessage().contains("Jamie Rivers"));
        verify(postService, never()).uploadPost(any());
    }

    @Test
    public void restore_memberOfPostedSummary_refused() {
        Post summary = pendingSummary();
        summary.setPostedStatus(true);
        post.setDraftStatus(DraftStatus.REJECTED);
        post.setSummaryPostId(50);
        when(postRepository.findById(50)).thenReturn(Optional.of(summary));

        assertThrows(IllegalStateException.class, () -> draftReviewService.restore(7));

        assertEquals(DraftStatus.REJECTED, post.getDraftStatus());
    }

    @Test
    public void restore_memberOfRejectedSummary_backToPending() {
        Post summary = pendingSummary();
        summary.setDraftStatus(DraftStatus.REJECTED);
        post.setDraftStatus(DraftStatus.REJECTED);
        post.setSummaryPostId(50);
        when(postRepository.findById(50)).thenReturn(Optional.of(summary));

        draftReviewService.restore(7);

        assertEquals(DraftStatus.PENDING_REVIEW, post.getDraftStatus());
    }
}
