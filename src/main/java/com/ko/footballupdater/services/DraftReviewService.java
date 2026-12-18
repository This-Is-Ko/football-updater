package com.ko.footballupdater.services;

import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.llm.VisionQaService;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.PhotoPermissionStatus;
import com.ko.footballupdater.models.PhotoTier;
import com.ko.footballupdater.models.form.StatisticEntryGenerateDto;
import com.ko.footballupdater.photo.PhotoPipelineService;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.UploadDestination;
import com.ko.footballupdater.models.form.ImageUrlEntry;
import com.ko.footballupdater.models.form.UploadPostDto;
import com.ko.footballupdater.repositories.PostRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Approval queue actions for generated drafts.
 */
@Slf4j
@Service
public class DraftReviewService {

    private static final int PAGE_SIZE = 50;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private PostService postService;

    @Autowired
    private PostDraftService postDraftService;

    @Autowired
    private PhotoPipelineService photoPipelineService;

    @Autowired
    private VisionQaService visionQaService;

    @Autowired
    private PerformanceAnalysisService performanceAnalysisService;

    @Autowired
    private ImageGeneratorProperties imageGeneratorProperties;

    @Autowired
    private PhotoSourceAccountService photoSourceAccountService;

    // Guards against double submits posting twice, and against the photo re-scan changing a draft being approved.
    // Spring injects the shared bean, the default is for unit tests.
    @Autowired
    private DraftLocks draftLocks = new DraftLocks();

    /**
     * The featured stats of a draft and the entries drawn on its standout image.
     */
    public record StandoutStats(List<String> featuredStats, List<StatisticEntryGenerateDto> selectedStats) {
    }

    public List<Post> getPendingDrafts() {
        return postRepository.findByDraftStatusOrderByDateGeneratedDesc(DraftStatus.PENDING_REVIEW, PageRequest.of(0, PAGE_SIZE));
    }

    public List<Post> getRejectedDrafts() {
        return postRepository.findByDraftStatusOrderByDateGeneratedDesc(DraftStatus.REJECTED, PageRequest.of(0, 20));
    }

    /**
     * Publish the draft to Instagram through the existing upload path, with its images in their current order.
     *
     * @param caption    edited caption from the review page, the stored caption is used when blank
     * @param imageCount how many images to post from the front, null posts them all. 1 on a standout post posts
     *                   the standout image only
     */
    public void approve(Integer postId, String caption, Integer imageCount) throws Exception {
        approve(postId, caption, imageCount, null);
    }

    /**
     * @param shownFirstImage the first image URL the review page showed, null to skip the check. Approval is refused
     *                        when it no longer matches, for example after the scheduled photo search found a better photo.
     */
    public void approve(Integer postId, String caption, Integer imageCount, String shownFirstImage) throws Exception {
        lock(postId);
        try {
            Post post = postService.getPostById(postId);
            if (!DraftStatus.PENDING_REVIEW.equals(post.getDraftStatus())) {
                throw new IllegalStateException("Post is not pending review");
            }
            requireNotProcessing(post);
            if (post.isPostedStatus()) {
                throw new IllegalStateException("Post has already been posted");
            }
            if (PhotoPermissionStatus.PENDING.equals(post.getPhotoPermissionStatus())) {
                throw new IllegalStateException("Ask the photo owner first, then mark permission as given");
            }
            List<String> imageUrls = post.getImagesUrls();
            if (imageUrls.isEmpty()) {
                throw new IllegalStateException("Post has no images to upload");
            }
            if (shownFirstImage != null && !shownFirstImage.equals(imageUrls.get(0))) {
                throw new IllegalStateException("The standout image changed since the page was opened (a newer photo was found),"
                        + " check it again before approving");
            }
            if (imageCount != null && (imageCount < 1 || imageCount > imageUrls.size())) {
                throw new IllegalArgumentException("Pick between 1 and " + imageUrls.size() + " images to post");
            }
            int postedCount = imageCount != null ? imageCount : imageUrls.size();
            requireNoMemberPosted(post);

            UploadPostDto uploadPostDto = new UploadPostDto();
            uploadPostDto.setPostId(postId);
            List<ImageUrlEntry> entries = new ArrayList<>();
            for (int i = 0; i < imageUrls.size(); i++) {
                // Index 0 leaves the image out of the upload
                entries.add(new ImageUrlEntry(i < postedCount ? i + 1 : 0, imageUrls.get(i)));
            }
            uploadPostDto.setImageUrls(entries);
            uploadPostDto.setCaption(withPhotoCredit(caption != null && !caption.isBlank() ? caption : post.getCaption(), post));
            uploadPostDto.setUploadDestination(UploadDestination.INSTAGRAM);

            // Marks the post as posted and approved on success
            postService.uploadPost(uploadPostDto);
            log.atInfo().setMessage("Draft approved and posted to Instagram").addKeyValue("postId", postId)
                    .addKeyValue("imagesPosted", postedCount).addKeyValue("imagesTotal", imageUrls.size()).log();
        } finally {
            draftLocks.unlock(postId);
        }
    }

    private void lock(Integer postId) {
        if (!draftLocks.tryLock(postId)) {
            throw new IllegalStateException("Another action is running on this draft (approving or a photo search), try again in a moment");
        }
    }

    /**
     * Use a photo URL pasted by the reviewer as the standout background: download it with limits, frame it,
     * regenerate the standout image, store the source and licence, and re-run vision QA.
     */
    public void usePhotoUrl(Integer postId, String photoUrl, String licence) throws Exception {
        lock(postId);
        try {
            Post post = postService.getPostById(postId);
            if (!DraftStatus.PENDING_REVIEW.equals(post.getDraftStatus())) {
                throw new IllegalStateException("Post is not pending review");
            }
            requireNotProcessing(post);
            StandoutStats stats = standoutStats(post);
            PhotoPipelineService.SelectedPhoto photo = photoPipelineService.prepareManualPhoto(post, photoUrl, licence);
            regenerateStandout(post, stats, photo);
            postRepository.save(post);
            log.atInfo().setMessage("Standout image regenerated with reviewer photo").addKeyValue("postId", postId).log();
        } finally {
            draftLocks.unlock(postId);
        }
    }

    /**
     * The stats to draw on a player draft's standout image: its featured stats, or the rule-based highlights.
     *
     * @throws IllegalStateException when the draft can't have a standout image
     */
    public StandoutStats standoutStats(Post post) {
        if (post.getPlayer() == null || post.getPlayerMatchPerformanceStats() == null) {
            throw new IllegalStateException("Only player posts can use a photo");
        }
        if (!imageGeneratorProperties.isEnabled()) {
            throw new IllegalStateException("Image generation is disabled");
        }
        List<String> featuredStats = post.getFeaturedStats();
        if (featuredStats.isEmpty()) {
            featuredStats = performanceAnalysisService.highlightStatFields(post);
        }
        List<StatisticEntryGenerateDto> selectedStats = postDraftService.selectedStats(post, featuredStats);
        if (selectedStats.isEmpty()) {
            throw new IllegalStateException("No stats to feature on the standout image");
        }
        return new StandoutStats(featuredStats, selectedStats);
    }

    /**
     * Draw the standout image on the photo in place of the current standout image, record the photo and re-run
     * vision QA. The caller saves the post.
     */
    public void regenerateStandout(Post post, StandoutStats stats, PhotoPipelineService.SelectedPhoto photo) throws Exception {
        // Replace an existing standout image instead of adding another one
        if (PhotoTier.hasStandoutImage(post)) {
            List<String> urls = new ArrayList<>(post.getImagesUrls());
            urls.remove(0);
            post.setImagesUrls(urls);
        }
        postDraftService.renderStandout(post, stats.selectedStats(), photo);
        if (post.getFeaturedStats().isEmpty()) {
            post.setFeaturedStats(new ArrayList<>(stats.featuredStats()));
        }
        visionQaService.review(post);
    }

    /**
     * Add "\uD83D\uDCF8 @owner" to the caption when the photo has a known Instagram owner who isn't credited yet.
     */
    public static String withPhotoCredit(String caption, Post post) {
        String account = post.getPhotoAccount();
        if (account == null || account.isBlank()) {
            return caption;
        }
        String handle = "@" + account;
        String text = caption != null ? caption : "";
        if (text.toLowerCase(Locale.ROOT).contains(handle.toLowerCase(Locale.ROOT))) {
            return text;
        }
        return text.isBlank() ? "\uD83D\uDCF8 " + handle : text.stripTrailing() + "\n\n\uD83D\uDCF8 " + handle;
    }

    /**
     * Mark that the photo owner said yes. The account can be given here when the source didn't know it (hashtag
     * photos). With alwaysAllow, the account becomes GRANTED so its photos are used without asking next time.
     */
    public void grantPhotoPermission(Integer postId, String account, boolean alwaysAllow) {
        lock(postId);
        try {
            grantPhotoPermissionLocked(postId, account, alwaysAllow);
        } finally {
            draftLocks.unlock(postId);
        }
    }

    private void grantPhotoPermissionLocked(Integer postId, String account, boolean alwaysAllow) {
        Post post = postService.getPostById(postId);
        if (!DraftStatus.PENDING_REVIEW.equals(post.getDraftStatus())) {
            throw new IllegalStateException("Post is not pending review");
        }
        requireNotProcessing(post);
        if (post.getPhotoPermissionStatus() == null) {
            throw new IllegalStateException("This photo doesn't need permission");
        }
        String username = PhotoSourceAccountService.normaliseUsername(account);
        if (username != null) {
            post.setPhotoAccount(username);
            post.setPhotoLicence("\uD83D\uDCF8 @" + username);
        }
        post.setPhotoPermissionStatus(PhotoPermissionStatus.GRANTED);
        postRepository.save(post);
        if (alwaysAllow && post.getPhotoAccount() != null) {
            photoSourceAccountService.allowAlways(post.getPhotoAccount());
        }
        log.atInfo().setMessage("Photo permission marked as given").addKeyValue("postId", postId).log();
    }

    /**
     * Review actions wait until the draft is prepared: the preparation saves the whole post when a stage finishes,
     * which would undo a change made in the meantime.
     */
    public static void requireNotProcessing(Post post) {
        if (post.isProcessing()) {
            throw new IllegalStateException("The draft is still being prepared (waiting for " + post.getWaitingFor()
                    + "), try again when it's ready");
        }
    }

    /**
     * A summary can't be posted once one of its players has been posted on her own, it would post her twice.
     */
    private void requireNoMemberPosted(Post post) {
        if (!SummaryDraftService.isSummary(post) || post.getId() == null) {
            return;
        }
        List<String> posted = postRepository.findBySummaryPostId(post.getId()).stream()
                .filter(Post::isPostedStatus)
                .map(member -> member.getPlayer() != null ? member.getPlayer().getName() : "#" + member.getId())
                .toList();
        if (!posted.isEmpty()) {
            throw new IllegalStateException("Already posted on their own: " + String.join(", ", posted)
                    + ". Reject this summary and make a new one without them");
        }
    }

    public void reject(Integer postId) {
        lock(postId);
        try {
            Post post = postService.getPostById(postId);
            if (!DraftStatus.PENDING_REVIEW.equals(post.getDraftStatus())) {
                throw new IllegalStateException("Post is not pending review");
            }
            requireNotProcessing(post);
            post.setDraftStatus(DraftStatus.REJECTED);
            postRepository.save(post);
            log.atInfo().setMessage("Draft rejected").addKeyValue("postId", postId).log();
        } finally {
            draftLocks.unlock(postId);
        }
    }

    /**
     * Move a rejected (or editor-skipped) draft back into the queue.
     */
    public void restore(Integer postId) {
        Post post = postService.getPostById(postId);
        if (!DraftStatus.REJECTED.equals(post.getDraftStatus()) || post.isPostedStatus()) {
            throw new IllegalStateException("Only rejected, unposted drafts can be restored");
        }
        if (post.getSummaryPostId() != null) {
            Optional<Post> summary = postRepository.findById(post.getSummaryPostId());
            if (summary.isPresent() && summary.get().isPostedStatus()) {
                throw new IllegalStateException("This player was posted in summary #" + post.getSummaryPostId());
            }
        }
        post.setDraftStatus(DraftStatus.PENDING_REVIEW);
        postRepository.save(post);
    }
}
