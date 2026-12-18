package com.ko.footballupdater.unit.controllers;

import com.ko.footballupdater.controllers.views.PhoneReviewViewController;
import com.ko.footballupdater.interceptors.SecurityConfig;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.services.DraftReviewService;
import com.ko.footballupdater.services.DraftStageRetryService;
import com.ko.footballupdater.models.RetryStage;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.services.ReviewLinkService;
import com.ko.footballupdater.unit.llm.LlmTestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = PhoneReviewViewController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = {"dashboard.password=test-password"})
public class PhoneReviewViewControllerTest {

    private static final String TOKEN = "7.123.nonce.sig";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ReviewLinkService reviewLinkService;

    @MockBean
    private DraftReviewService draftReviewService;

    @MockBean
    private DraftStageRetryService draftStageRetryService;

    private Post post;

    @BeforeEach
    public void setup() {
        post = LlmTestData.post(7, "Jamie Rivers");
        post.setDraftStatus(DraftStatus.PENDING_REVIEW);
        post.setImagesUrls(List.of("https://s3/standout.jpg"));
        when(reviewLinkService.resolve(TOKEN)).thenReturn(Optional.of(post));
        when(reviewLinkService.resolveForView(TOKEN)).thenReturn(Optional.of(post));
        when(reviewLinkService.consume(TOKEN)).thenReturn(Optional.of(post));
    }

    @Test
    public void openLink_photoFoundLater_saysSoAndSendsShownImage() throws Exception {
        post.setPhotoUpgradedAt(new java.util.Date());
        mockMvc.perform(get("/review/" + TOKEN).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("A later search replaced the standout photo")))
                .andExpect(content().string(containsString("name=\"shownFirstImage\" value=\"https://s3/standout.jpg\"")));
    }

    @Test
    public void openLink_withoutLogin_showsDraftAndDoesNotApprove() throws Exception {
        mockMvc.perform(get("/review/" + TOKEN).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Jamie Rivers")))
                .andExpect(content().string(containsString("Approve and post")));
        verify(reviewLinkService, never()).consume(anyString());
        verify(draftReviewService, never()).approve(anyInt(), any(), any(), any());
    }

    @Test
    public void openLink_standoutPost_offersStandoutOnlyImageCount() throws Exception {
        post.setImagesUrls(List.of("https://s3/JamieRivers_2026_12_01_standout_stat_image_1.jpg", "https://s3/stats1.jpg", "https://s3/stats2.jpg"));
        mockMvc.perform(get("/review/" + TOKEN).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"imageCount\"")))
                .andExpect(content().string(containsString("All 3 images")))
                .andExpect(content().string(containsString("First 2")))
                .andExpect(content().string(containsString("1 - standout image only")));
    }

    @Test
    public void openLink_singleImage_hasNoImageCountSelector() throws Exception {
        mockMvc.perform(get("/review/" + TOKEN).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("name=\"imageCount\""))));
    }

    @Test
    public void openInvalidLink_showsExpiredMessage() throws Exception {
        mockMvc.perform(get("/review/bad").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("expired or was already used")))
                .andExpect(content().string(not(containsString("Approve and post"))));
    }

    @Test
    public void approve_withCsrf_consumesTokenAndApprovesWithCaption() throws Exception {
        mockMvc.perform(post("/review/" + TOKEN + "/approve").with(csrf()).param("caption", "Edited").param("shownFirstImage", "https://s3/standout.jpg"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Approved and posted")));
        verify(reviewLinkService).consume(TOKEN);
        verify(draftReviewService).approve(7, "Edited", null, "https://s3/standout.jpg");
    }

    @Test
    public void approve_withImageCount_passesItThrough() throws Exception {
        mockMvc.perform(post("/review/" + TOKEN + "/approve").with(csrf()).param("caption", "Edited").param("imageCount", "1"))
                .andExpect(status().isOk());
        verify(draftReviewService).approve(7, "Edited", 1, null);
    }

    @Test
    public void approve_withoutCsrf_forbidden() throws Exception {
        mockMvc.perform(post("/review/" + TOKEN + "/approve").param("caption", "Edited"))
                .andExpect(status().isForbidden());
        verify(draftReviewService, never()).approve(anyInt(), any(), any(), any());
    }

    @Test
    public void approve_usedToken_doesNothing() throws Exception {
        when(reviewLinkService.consume("used")).thenReturn(Optional.empty());
        mockMvc.perform(post("/review/used/approve").with(csrf()))
                .andExpect(content().string(containsString("expired or was already used")));
        verify(draftReviewService, never()).approve(anyInt(), any(), any(), any());
    }

    @Test
    public void approve_failure_restoresTokenForRetry() throws Exception {
        doThrow(new IllegalStateException("Instagram logged out")).when(draftReviewService).approve(eq(7), any(), any(), any());
        mockMvc.perform(post("/review/" + TOKEN + "/approve").with(csrf()))
                .andExpect(content().string(containsString("Instagram logged out")))
                .andExpect(content().string(containsString("Try again")));
        verify(reviewLinkService).restore(post, TOKEN);
    }

    @Test
    public void reject_withCsrf_rejects() throws Exception {
        mockMvc.perform(post("/review/" + TOKEN + "/reject").with(csrf()))
                .andExpect(content().string(containsString("Rejected")));
        verify(draftReviewService).reject(7);
    }

    private void failedStages() {
        post.setEditorStage(StageStatus.FALLBACK, "LLM call failed: LLM request failed with status 502: , rule-based pick");
        post.setPhotoStage(StageStatus.SKIPPED, "not a standout pick");
        post.setCaptionStage(StageStatus.FALLBACK, "LLM call failed: LLM request failed with status 502:");
        post.setQaStage(StageStatus.FAILED, "QA call failed: LLM request failed with status 502");
    }

    @Test
    public void openLink_failedStages_showsRetryButtonsPostingToTokenUrl() throws Exception {
        failedStages();
        mockMvc.perform(get("/review/" + TOKEN).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Retry failed stages")))
                .andExpect(content().string(containsString("action=\"/review/" + TOKEN + "/retry\"")))
                .andExpect(content().string(containsString("value=\"CAPTION\"")))
                .andExpect(content().string(containsString("Redo the editor for this post?")))
                // Photo was skipped on purpose, so it has no button
                .andExpect(content().string(not(containsString("value=\"PHOTO\""))))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
    }

    @Test
    public void openLink_whileProcessing_noRetryButtons() throws Exception {
        failedStages();
        post.setQaStage(StageStatus.RUNNING, null);
        mockMvc.perform(get("/review/" + TOKEN).accept(MediaType.TEXT_HTML))
                .andExpect(content().string(not(containsString("/retry"))))
                .andExpect(content().string(not(containsString("Retry failed stages"))));
    }

    @Test
    public void retry_withCsrf_startsRetryAndKeepsTheLink() throws Exception {
        when(draftStageRetryService.startRetry(7, RetryStage.FAILED)).thenReturn(List.of(RetryStage.EDITOR, RetryStage.PHOTO, RetryStage.CAPTION, RetryStage.QA));
        mockMvc.perform(post("/review/" + TOKEN + "/retry").with(csrf()).param("stage", "FAILED"))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl("/review/" + TOKEN))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("message", "Retrying Editor, Photo, Caption and Vision QA…"));
        verify(draftStageRetryService).startRetry(7, RetryStage.FAILED);
        verify(reviewLinkService, never()).consume(anyString());

        // The link still approves afterwards
        mockMvc.perform(post("/review/" + TOKEN + "/approve").with(csrf()))
                .andExpect(content().string(containsString("Approved and posted")));
    }

    @Test
    public void retry_withoutCsrf_forbidden() throws Exception {
        mockMvc.perform(post("/review/" + TOKEN + "/retry").param("stage", "QA")).andExpect(status().isForbidden());
        verify(draftStageRetryService, never()).startRetry(any(), any());
    }

    @Test
    public void retry_invalidToken_startsNothing() throws Exception {
        mockMvc.perform(post("/review/bad/retry").with(csrf()).param("stage", "QA"))
                .andExpect(content().string(containsString("expired or was already used")));
        verify(draftStageRetryService, never()).startRetry(any(), any());
    }

    @Test
    public void retry_refused_showsReasonOnThePage() throws Exception {
        when(draftStageRetryService.startRetry(7, RetryStage.QA)).thenThrow(new IllegalStateException("This draft is already being retried"));
        mockMvc.perform(post("/review/" + TOKEN + "/retry").with(csrf()).param("stage", "QA"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("message", "Retry failed - This draft is already being retried"));
    }

    @Test
    public void openLink_editorLeftPostOut_saysSoInsteadOfExpired() throws Exception {
        post.setDraftStatus(DraftStatus.REJECTED);
        post.setLlmReason("Skipped by editor: only 12 minutes");
        mockMvc.perform(get("/review/" + TOKEN).accept(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("The editor left this post out")))
                .andExpect(content().string(not(containsString("expired"))))
                .andExpect(content().string(not(containsString("Approve and post"))));
    }

    @Test
    public void openLink_postedElsewhere_saysAlreadyPosted() throws Exception {
        post.setPostedStatus(true);
        mockMvc.perform(get("/review/" + TOKEN).accept(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("Already posted")))
                .andExpect(content().string(not(containsString("Approve and post"))));
    }
}
