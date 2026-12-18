package com.ko.footballupdater.services;

import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.llm.CaptionAgent;
import com.ko.footballupdater.llm.EditorAgent;
import com.ko.footballupdater.llm.LlmClient;
import com.ko.footballupdater.llm.models.EditorPostType;
import com.ko.footballupdater.llm.models.EditorResult;
import com.ko.footballupdater.llm.models.ValidatedEditorDecision;
import com.ko.footballupdater.models.CaptionSource;
import com.ko.footballupdater.models.DraftStages;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.PostType;
import com.ko.footballupdater.models.RetryStage;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.services.PostDraftService.StandoutImageResult;
import com.ko.footballupdater.utils.OpenEntityManagerRunner;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * Runs a draft's preparation stages again when the reviewer asks, from the dashboard or a phone review link.
 * The checks run straight away so the page can show what's wrong; the stages run in the background and save as
 * they go, so the review pages show progress the same way as on the first run.
 */
@Slf4j
@Service
public class DraftStageRetryService {

    private static final String STANDOUT_IMAGE_MARKER = "_standout_stat_image_";

    @Autowired
    private PostService postService;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private PostDraftService postDraftService;

    @Autowired
    private EditorAgent editorAgent;

    @Autowired
    private CaptionAgent captionAgent;

    @Autowired
    private LlmClient llmClient;

    @Autowired
    private ImageGeneratorProperties imageGeneratorProperties;

    @Autowired
    private OpenEntityManagerRunner openEntityManagerRunner;

    // Spring injects the shared bean, the default is for unit tests
    @Autowired
    private DraftLocks draftLocks = new DraftLocks();

    // Posts with a retry queued or running, so one post never has two at once
    private final Set<Integer> inProgress = ConcurrentHashMap.newKeySet();

    private final ExecutorService ownExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "draft-stage-retry");
        thread.setDaemon(true);
        return thread;
    });

    private Executor executor = ownExecutor;

    // For tests, to run retries on the calling thread
    void setExecutor(Executor executor) {
        this.executor = executor;
    }

    @PreDestroy
    void shutdown() {
        ownExecutor.shutdownNow();
    }

    /**
     * Checks the retry can run, marks its stages, and queues it.
     *
     * @return the stages that will run, in order, for the message to the reviewer
     * @throws IllegalStateException with a message for the reviewer when the retry can't run
     */
    public List<RetryStage> startRetry(Integer postId, RetryStage stage) {
        if (postId == null || stage == null) {
            throw new IllegalStateException("Choose a draft and a stage to retry");
        }
        // Held while checking and marking the stages, so a review action or the scheduled photo search can't load
        // the draft in between. Once marked, the running stages hold them off.
        if (!draftLocks.tryLock(postId)) {
            throw new IllegalStateException("Another action is running on this draft (approving or a photo search), try again in a moment");
        }
        List<RetryStage> stages;
        try {
            Post post = postService.getPostById(postId);
            requireRetryable(post);
            stages = plan(post, stage);
            if (!inProgress.add(postId)) {
                throw new IllegalStateException("This draft is already being retried");
            }
            try {
                Snapshot before = Snapshot.of(post);
                markStages(post, stages);
                postRepository.save(post);
                // The reviewer asked, so try the server even if it looked down a moment ago
                llmClient.clearUnavailable();
                executor.execute(() -> run(postId, stages, before));
            } catch (RuntimeException ex) {
                inProgress.remove(postId);
                throw ex;
            }
        } finally {
            draftLocks.unlock(postId);
        }
        log.atInfo().setMessage("Draft stage retry queued").addKeyValue("postId", postId).addKeyValue("stages", stages).log();
        return stages;
    }

    /**
     * "Caption and Vision QA", for messages.
     */
    public static String describe(List<RetryStage> stages) {
        List<String> labels = stages.stream().map(RetryStage::getLabel).toList();
        if (labels.size() <= 1) {
            return String.join("", labels);
        }
        return String.join(", ", labels.subList(0, labels.size() - 1)) + " and " + labels.get(labels.size() - 1);
    }

    private void requireRetryable(Post post) {
        if (!DraftStatus.PENDING_REVIEW.equals(post.getDraftStatus()) || post.isPostedStatus()) {
            throw new IllegalStateException("Only drafts pending review can be retried");
        }
        if (post.getPlayer() == null || post.getPlayerMatchPerformanceStats() == null) {
            throw new IllegalStateException("Only player drafts can be retried");
        }
        if (post.getEditorStatus() == null) {
            throw new IllegalStateException("This draft was made before stages were tracked");
        }
        if (post.isProcessing()) {
            throw new IllegalStateException("The draft is still being prepared (waiting for " + post.getWaitingFor()
                    + "), try again when it's ready");
        }
    }

    /**
     * The stages to run, in order. An editor retry also runs every stage after it; a photo or caption retry also
     * runs QA, which checks the image and caption.
     */
    List<RetryStage> plan(Post post, RetryStage stage) {
        List<RetryStage> requested = stage == RetryStage.FAILED ? DraftStages.failedStages(post) : List.of(stage);
        if (requested.isEmpty()) {
            throw new IllegalStateException("No stage failed, so there's nothing to retry");
        }
        if (stage != RetryStage.FAILED && !DraftStages.canRetry(post, stage)) {
            throw new IllegalStateException(stage.getLabel() + " doesn't apply to this draft");
        }
        List<RetryStage> stages = new ArrayList<>(requested);
        if (stages.contains(RetryStage.EDITOR)) {
            stages = new ArrayList<>(List.of(RetryStage.EDITOR, RetryStage.PHOTO, RetryStage.CAPTION, RetryStage.QA));
        } else if ((stages.contains(RetryStage.PHOTO) || stages.contains(RetryStage.CAPTION)) && !stages.contains(RetryStage.QA)) {
            stages.add(RetryStage.QA);
        }
        boolean needsLlm = stages.stream().anyMatch(s -> s != RetryStage.PHOTO);
        if (needsLlm && !llmClient.isEnabled()) {
            throw new IllegalStateException("The LLM is off (llm.enabled=false), so " + describe(stages) + " can't run again");
        }
        if (stages.contains(RetryStage.PHOTO) && !stages.contains(RetryStage.EDITOR) && !imageGeneratorProperties.isEnabled()) {
            throw new IllegalStateException("Image generation is off, so the photo can't run again");
        }
        return stages;
    }

    private static void markStages(Post post, List<RetryStage> stages) {
        boolean first = true;
        for (RetryStage stage : stages) {
            setStage(post, stage, first ? StageStatus.RUNNING : StageStatus.PENDING, null);
            first = false;
        }
    }

    private void run(Integer postId, List<RetryStage> stages, Snapshot before) {
        Post post = null;
        try {
            post = openEntityManagerRunner.run(() -> {
                Post loaded = postService.getPostById(postId);
                runStages(loaded, stages, before);
                return loaded;
            });
            log.atInfo().setMessage("Draft stage retry finished").addKeyValue("postId", postId).addKeyValue("stages", stages).log();
        } catch (Exception ex) {
            log.atWarn().setMessage("Draft stage retry failed").setCause(ex).addKeyValue("postId", postId).log();
            finishAfterFailure(postId, post, before, ex);
        } finally {
            inProgress.remove(postId);
        }
    }

    /**
     * Runs the stages on the loaded post and saves it. An exception is left to {@link #run} to finish the draft.
     */
    void runStages(Post post, List<RetryStage> stages, Snapshot before) {
        if (stages.contains(RetryStage.EDITOR)) {
            boolean decided = retryEditor(post, before);
            if (!decided || DraftStatus.REJECTED.equals(post.getDraftStatus())) {
                // No new decision, so the later stages keep what they had; or the post was left out
                finish(post, before);
                return;
            }
        }
        // An editor retry already ran the photo stage for its new decision
        if (stages.contains(RetryStage.PHOTO) && !stages.contains(RetryStage.EDITOR)) {
            retryPhoto(post);
        }
        if (stages.contains(RetryStage.CAPTION)) {
            retryCaption(post);
        }
        if (stages.contains(RetryStage.QA)) {
            postDraftService.runQaStage(post);
        }
        finish(post, before);
    }

    private void finish(Post post, Snapshot before) {
        // Nothing is ever left waiting
        before.restoreUnstarted(post);
        PostDraftService.failUnfinishedStages(post, "retry stopped early");
        postRepository.save(post);
    }

    /**
     * Decide again on this one post, with the recent unposted posts as context. Summary groups from a retry are
     * ignored, and a summary suggestion already in the reason is kept.
     *
     * @return false when the LLM didn't decide, so nothing after the editor should change
     */
    private boolean retryEditor(Post post, Snapshot before) {
        post.setEditorStage(StageStatus.RUNNING, null);
        postDraftService.save(post);
        EditorResult result = editorAgent.decide(List.of(post), postDraftService.contextPostsFor(List.of(post)));
        ValidatedEditorDecision decision = result.decisions().get(post.getId());
        if (decision == null || !decision.fromLlm()) {
            String why = decision == null ? "the editor gave no decision"
                    : (decision.fallbackReason() != null ? decision.fallbackReason() : "the LLM didn't decide");
            // Keep the decision the draft already has: a rule-based pick again would only churn the draft
            post.setEditorStage(before.status(RetryStage.EDITOR), "retry failed: " + why + ", kept the earlier pick");
            return false;
        }
        String summaryNote = PostDraftService.summaryNoteOf(post.getLlmReason());
        boolean included = postDraftService.applyEditorDecision(post, decision, summaryNote);
        if (included && !(EditorPostType.STANDOUT.equals(decision.postType()) && !decision.featuredStats().isEmpty())) {
            // No longer a standout pick: drop the standout image made for the earlier decision
            removeStandoutImage(post);
        }
        if (included) {
            runPhotoStage(post, decision);
        }
        return true;
    }

    private void retryPhoto(Post post) {
        ValidatedEditorDecision decision = new ValidatedEditorDecision(post.getId(), true, EditorPostType.STANDOUT,
                new ArrayList<>(post.getFeaturedStats()), null, true, null, false);
        runPhotoStage(post, decision);
    }

    /**
     * Run the photo stage, then tidy the images: a new standout image replaces the old one; with no new image the
     * old one stays.
     */
    private void runPhotoStage(Post post, ValidatedEditorDecision decision) {
        boolean hadStandout = standoutUrl(post) != null;
        StandoutImageResult result = postDraftService.runPhotoStage(post, decision);
        if (result == StandoutImageResult.GENERATED || result == StandoutImageResult.GENERATED_WITH_PHOTO) {
            List<String> urls = new ArrayList<>(post.getImagesUrls());
            String newStandout = urls.get(0);
            urls.removeIf(url -> url.contains(STANDOUT_IMAGE_MARKER) && !url.equals(newStandout));
            post.setImagesUrls(urls);
            if (result == StandoutImageResult.GENERATED) {
                // On the player base image, so no photo to credit any more
                clearPhoto(post);
            }
        } else if (result != null && hadStandout) {
            post.setPhotoStage(post.getPhotoStatus(), (post.getPhotoNote() != null ? post.getPhotoNote() + ", " : "")
                    + "kept the previous standout image");
        }
    }

    /**
     * Write the caption again. When the earlier caption was from the LLM and this one isn't, the earlier caption is
     * kept rather than swapped for the template.
     */
    private void retryCaption(Post post) {
        String previousCaption = post.getCaption();
        CaptionSource previousSource = post.getCaptionSource();
        postDraftService.runCaptionStage(post, post.getFeaturedStats(), captionAgent.loadKnownNames());
        if (CaptionSource.LLM.equals(previousSource) && !CaptionSource.LLM.equals(post.getCaptionSource())) {
            String why = post.getCaptionNote() != null ? post.getCaptionNote() : "no new caption";
            post.setCaption(previousCaption);
            post.setCaptionSource(previousSource);
            post.setCaptionStage(StageStatus.DONE, "redo failed (" + why + "), kept the previous caption");
        }
    }

    private static String standoutUrl(Post post) {
        return post.getImagesUrls().stream().filter(url -> url.contains(STANDOUT_IMAGE_MARKER)).findFirst().orElse(null);
    }

    private void removeStandoutImage(Post post) {
        if (standoutUrl(post) == null) {
            return;
        }
        List<String> urls = new ArrayList<>(post.getImagesUrls());
        urls.removeIf(url -> url.contains(STANDOUT_IMAGE_MARKER));
        post.setImagesUrls(urls);
        if (PostType.STANDOUT_STATS_POST.equals(post.getPostType())) {
            post.setPostType(PostType.ALL_STAT_POST);
        }
        clearPhoto(post);
    }

    private void clearPhoto(Post post) {
        post.setPhotoSourceUrl(null);
        post.setPhotoSourceName(null);
        post.setPhotoLicence(null);
        post.setPhotoAccount(null);
        post.setPhotoPageUrl(null);
        post.setPhotoPermissionStatus(null);
        postDraftService.applyMatchResult(post, null);
    }

    /**
     * After an unexpected error: stages the retry never started get back what they had, and the one that was running
     * is marked failed, so the draft never stays "processing".
     */
    private void finishAfterFailure(Integer postId, Post post, Snapshot before, Exception ex) {
        try {
            Post target = post != null ? post : postService.getPostById(postId);
            before.restoreUnstarted(target);
            PostDraftService.failUnfinishedStages(target, "retry failed: " + ex.getMessage());
            postRepository.save(target);
        } catch (Exception saveEx) {
            log.atWarn().setMessage("Unable to save the draft after a failed retry").setCause(saveEx).addKeyValue("postId", postId).log();
        }
    }

    private static void setStage(Post post, RetryStage stage, StageStatus status, String note) {
        switch (stage) {
            case EDITOR -> post.setEditorStage(status, note);
            case PHOTO -> post.setPhotoStage(status, note);
            case CAPTION -> post.setCaptionStage(status, note);
            case QA -> post.setQaStage(status, note);
            default -> {
            }
        }
    }

    /**
     * Each stage's status and note before the retry, so stages it marked PENDING but never started can get them
     * back.
     */
    record Snapshot(Map<RetryStage, StageStatus> statuses, Map<RetryStage, String> notes) {

        static Snapshot of(Post post) {
            Map<RetryStage, StageStatus> statuses = new EnumMap<>(RetryStage.class);
            Map<RetryStage, String> notes = new EnumMap<>(RetryStage.class);
            statuses.put(RetryStage.EDITOR, post.getEditorStatus());
            notes.put(RetryStage.EDITOR, post.getEditorNote());
            statuses.put(RetryStage.PHOTO, post.getPhotoStatus());
            notes.put(RetryStage.PHOTO, post.getPhotoNote());
            statuses.put(RetryStage.CAPTION, post.getCaptionStatus());
            notes.put(RetryStage.CAPTION, post.getCaptionNote());
            statuses.put(RetryStage.QA, post.getQaStatus());
            notes.put(RetryStage.QA, post.getQaNote());
            return new Snapshot(statuses, notes);
        }

        StageStatus status(RetryStage stage) {
            return statuses.get(stage);
        }

        void restoreUnstarted(Post post) {
            restore(post, RetryStage.EDITOR, post.getEditorStatus());
            restore(post, RetryStage.PHOTO, post.getPhotoStatus());
            restore(post, RetryStage.CAPTION, post.getCaptionStatus());
            restore(post, RetryStage.QA, post.getQaStatus());
        }

        private void restore(Post post, RetryStage stage, StageStatus current) {
            StageStatus previous = statuses.get(stage);
            if (current == StageStatus.PENDING && previous != null && !previous.isUnfinished()) {
                setStage(post, stage, previous, notes.get(stage));
            }
        }

        @Override
        public String toString() {
            return statuses.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", "));
        }
    }
}
