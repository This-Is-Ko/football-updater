package com.ko.footballupdater.services;

import com.ko.footballupdater.configuration.FaceMatchingProperties;
import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.configuration.InstagramPostProperies;
import com.ko.footballupdater.configuration.LlmProperties;
import com.ko.footballupdater.llm.CaptionAgent;
import com.ko.footballupdater.llm.EditorAgent;
import com.ko.footballupdater.llm.LlmClient;
import com.ko.footballupdater.llm.VisionQaService;
import com.ko.footballupdater.llm.models.EditorPostType;
import com.ko.footballupdater.llm.models.EditorResult;
import com.ko.footballupdater.llm.models.ValidatedEditorDecision;
import com.ko.footballupdater.llm.models.ValidatedSummaryGroup;
import com.ko.footballupdater.models.CaptionSource;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.PhotoPermission;
import com.ko.footballupdater.models.PhotoPermissionStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.PostType;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.models.form.StatisticEntryGenerateDto;
import com.ko.footballupdater.photo.MatchResult;
import com.ko.footballupdater.photo.PhotoPipelineService;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.utils.PostHelper;
import com.ko.footballupdater.utils.StatFieldHelper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Turns newly created posts into drafts for the approval queue: runs the editor agent, generates standout
 * images for STANDOUT picks and writes captions with the caption agent. Every step has a non-LLM fallback,
 * so a failure here never stops posts being saved.
 */
@Slf4j
@Service
public class PostDraftService {

    private static final Map<String, String> SINGULAR_FIELD_NAMES = Map.of(
            "goals", "goal",
            "assists", "assist",
            "yellowCards", "yellowCard",
            "redCards", "redCard"
    );

    @Autowired(required = false)
    private FaceMatchingProperties faceMatchingProperties;

    @Autowired
    private EditorAgent editorAgent;

    @Autowired
    private PhotoPipelineService photoPipelineService;

    @Autowired
    private VisionQaService visionQaService;

    @Autowired
    private CaptionAgent captionAgent;

    @Autowired
    private LlmClient llmClient;

    @Autowired
    private LlmProperties llmProperties;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private ImageGeneratorService imageGeneratorService;

    @Autowired
    private AmazonS3Service amazonS3Service;

    @Autowired
    private ImageGeneratorProperties imageGeneratorProperties;

    @Autowired
    private InstagramPostProperies instagramPostProperies;

    @Autowired
    private PostHelper postHelper;

    @Autowired
    private SummaryDraftService summaryDraftService;

    /**
     * @param newPosts posts created by this player update, already saved so they have ids
     * @return summary drafts built from the editor's summary groups, empty when automatic summaries are off
     */
    public List<Post> processNewPosts(List<Post> newPosts) {
        if (newPosts == null || newPosts.isEmpty()) {
            return new ArrayList<>();
        }
        // Drafts show in the review queue straight away, with every stage pending, and are saved as each stage moves
        for (Post post : newPosts) {
            post.setDraftStatus(DraftStatus.PENDING_REVIEW);
            post.setCaptionSource(CaptionSource.TEMPLATE);
            post.setEditorStage(StageStatus.RUNNING, null);
            post.setPhotoStage(StageStatus.PENDING, null);
            post.setCaptionStage(StageStatus.PENDING, null);
            post.setQaStage(StageStatus.PENDING, null);
            save(post);
        }

        Set<Integer> finished = new HashSet<>();
        EditorResult editorResult;
        try {
            editorResult = prepareDrafts(newPosts, finished);
        } finally {
            // Nothing is left pending if preparing stopped early, so the reviewer isn't kept waiting
            for (Post post : newPosts) {
                if (!finished.contains(post.getId())) {
                    failUnfinishedStages(post, "draft preparation stopped early");
                    save(post);
                }
            }
        }
        // After the player drafts, so a summary only uses posts the editor kept
        try {
            return summaryDraftService.createDrafts(editorResult.summaryGroups(), newPosts);
        } catch (Exception ex) {
            log.atWarn().setMessage("Unable to build summary drafts").setCause(ex).log();
            return new ArrayList<>();
        }
    }

    private EditorResult prepareDrafts(List<Post> newPosts, Set<Integer> finished) {
        EditorResult editorResult = editorAgent.decide(newPosts, loadContextPosts(newPosts));
        Map<Integer, String> summaryNotes = summaryGroupNotes(editorResult.summaryGroups(), newPosts);

        boolean llmEnabled = llmClient.isEnabled();
        Set<String> knownNames = llmEnabled ? captionAgent.loadKnownNames() : new HashSet<>();
        int captionsGenerated = 0;

        for (Post post : newPosts) {
            try {
                ValidatedEditorDecision decision = editorResult.decisions().get(post.getId());
                if (decision == null) {
                    post.setEditorStage(StageStatus.FAILED, "the editor gave no decision for this post");
                    skipRemainingStages(post, "no editor decision");
                    save(post);
                    finished.add(post.getId());
                    continue;
                }
                if (!applyEditorDecision(post, decision, summaryNotes.get(post.getId()))) {
                    save(post);
                    finished.add(post.getId());
                    continue;
                }
                runPhotoStage(post, decision);

                if (!llmEnabled) {
                    post.setCaptionStage(StageStatus.SKIPPED, "LLM is off");
                } else if (captionsGenerated >= llmProperties.getMaxPostsPerRun()) {
                    post.setCaptionStage(StageStatus.SKIPPED, "over the LLM per-run limit (" + llmProperties.getMaxPostsPerRun() + ")");
                } else {
                    runCaptionStage(post, decision.featuredStats(), knownNames);
                    captionsGenerated++;
                }
                // Flags problems for the reviewer only, skipped when the LLM is disabled
                if (llmEnabled) {
                    runQaStage(post);
                } else {
                    post.setQaStage(StageStatus.SKIPPED, "LLM is off");
                }
                postRepository.save(post);
                finished.add(post.getId());
            } catch (Exception ex) {
                log.atWarn().setMessage("Unable to prepare draft, keeping template caption").setCause(ex).addKeyValue("postId", post.getId()).log();
                failUnfinishedStages(post, "draft preparation failed: " + ex.getMessage());
                save(post);
                finished.add(post.getId());
            }
        }
        return editorResult;
    }

    /**
     * Puts the editor's decision on the post: the editor stage, featured stats and reason. When the editor left the
     * post out, the draft is rejected and the later stages are marked skipped.
     *
     * @param summaryNote the summary group suggestion for this post, may be null
     * @return false when the editor left the post out
     */
    public boolean applyEditorDecision(Post post, ValidatedEditorDecision decision, String summaryNote) {
        setEditorStage(post, decision);
        post.setFeaturedStats(new ArrayList<>(decision.featuredStats()));
        String reason = decision.reason() != null ? decision.reason() : "";
        if (!decision.include()) {
            post.setDraftStatus(DraftStatus.REJECTED);
            post.setLlmReason(truncate(("Skipped by editor: " + reason).trim(), 2000));
            skipRemainingStages(post, "left out by the editor");
            return false;
        }
        if (summaryNote != null && !summaryNote.isBlank()) {
            reason = reason + " " + summaryNote;
        }
        post.setLlmReason(truncate(reason.trim(), 2000));
        return true;
    }

    /**
     * Makes the standout image for a STANDOUT pick with featured stats, or marks the photo stage skipped. Writes
     * what happened into the reason, in place of any earlier photo note.
     *
     * @return what happened to the standout image, null when the post doesn't get one
     */
    public StandoutImageResult runPhotoStage(Post post, ValidatedEditorDecision decision) {
        StringBuilder photoReason = new StringBuilder();
        StandoutImageResult imageResult = null;
        if (EditorPostType.STANDOUT.equals(decision.postType()) && !decision.featuredStats().isEmpty()) {
            post.setPhotoStage(StageStatus.RUNNING, null);
            save(post);
            List<String> photoNotes = new ArrayList<>();
            imageResult = generateStandoutImage(post, decision.featuredStats(), photoNotes);
            setPhotoStage(post, imageResult, photoNotes);
            if (imageResult == StandoutImageResult.DISABLED || imageResult == StandoutImageResult.NO_STATS
                    || imageResult == StandoutImageResult.NOT_GENERATED) {
                photoReason.append(" (standout image not generated)");
            } else if (imageResult == StandoutImageResult.SKIPPED_NO_PHOTO) {
                photoReason.append(" (standout image skipped: no photo found and no player standout base image,"
                        + " add one with \"Use photo URL\")");
            } else if (imageResult == StandoutImageResult.GENERATED_WITH_PHOTO) {
                photoReason.append(" (standout image uses a photo from ").append(post.getPhotoSourceName()).append(")");
            } else if (imageResult == StandoutImageResult.GENERATED) {
                photoReason.append(" (standout image uses the player standout base image)");
            }
            if (imageResult != StandoutImageResult.GENERATED_WITH_PHOTO && !photoNotes.isEmpty()) {
                photoReason.append(Post.PHOTO_SEARCH_MARKER).append(String.join("; ", photoNotes)).append(".");
            }
        } else if (EditorPostType.SUMMARY_MEMBER.equals(decision.postType())) {
            photoReason.append(" (suggested for a summary post)");
            post.setPhotoStage(StageStatus.SKIPPED, "suggested for a summary post, no standout image");
        } else {
            post.setPhotoStage(StageStatus.SKIPPED, EditorPostType.STANDOUT.equals(decision.postType())
                    ? "no featured stats for a standout image" : "not a standout pick");
        }
        post.setLlmReason(truncate(withPhotoReason(post.getLlmReason(), photoReason.toString()), 2000));
        return imageResult;
    }

    private static final String SUMMARY_NOTE_START = " Summary group suggestion";
    private static final java.util.regex.Pattern PHOTO_REASON =
            java.util.regex.Pattern.compile("\\s*\\((?:standout image [^)]*|suggested for a summary post)\\)");

    /**
     * The reason with its photo note replaced: removes an earlier "(standout image ...)" or "(suggested for a
     * summary post)" note and photo search notes, and puts the new note before any summary group suggestion.
     */
    public static String withPhotoReason(String reason, String photoReason) {
        String text = reason != null ? reason : "";
        String summary = "";
        int summaryIndex = text.indexOf(SUMMARY_NOTE_START);
        if (summaryIndex >= 0) {
            summary = text.substring(summaryIndex);
            text = text.substring(0, summaryIndex);
        }
        int notesIndex = text.indexOf(Post.PHOTO_SEARCH_MARKER);
        if (notesIndex >= 0) {
            text = text.substring(0, notesIndex);
        }
        text = PHOTO_REASON.matcher(text).replaceAll("");
        return (text + photoReason + summary).trim();
    }

    /**
     * The summary group suggestion at the end of a reason, or null when there is none.
     */
    public static String summaryNoteOf(String reason) {
        if (reason == null) {
            return null;
        }
        int index = reason.indexOf(SUMMARY_NOTE_START);
        return index < 0 ? null : reason.substring(index).trim();
    }

    /**
     * Writes the caption with the caption agent, falling back to the template caption.
     */
    public void runCaptionStage(Post post, List<String> featuredStats, Set<String> knownNames) {
        post.setCaptionStage(StageStatus.RUNNING, null);
        save(post);
        String hashtagSuffix = postHelper.generateCaptionHashtagSuffix(post, instagramPostProperies.getDefaultHashtags());
        CaptionAgent.CaptionResult captionResult = captionAgent.generateCaption(post, featuredStats, hashtagSuffix, knownNames);
        post.setCaption(captionResult.caption());
        post.setCaptionSource(captionResult.source());
        post.setCaptionStage(captionResult.stage(), captionResult.note());
    }

    /**
     * Runs vision QA on the post's images and caption. The verdict is for the reviewer only.
     */
    public void runQaStage(Post post) {
        post.setQaStage(StageStatus.RUNNING, null);
        save(post);
        visionQaService.review(post);
        if (post.getQaStatus() == null || post.getQaStatus().isUnfinished()) {
            post.setQaStage(StageStatus.FAILED, "QA gave no result");
        }
    }

    /**
     * Recent unposted posts sent to the editor as context with the given new posts.
     */
    public List<Post> contextPostsFor(List<Post> newPosts) {
        return loadContextPosts(newPosts);
    }

    private static void setEditorStage(Post post, ValidatedEditorDecision decision) {
        if (decision.fromLlm()) {
            post.setEditorStage(StageStatus.DONE, null);
        } else {
            String why = decision.fallbackReason() != null ? decision.fallbackReason() : "LLM didn't decide";
            post.setEditorStage(decision.llmFailed() ? StageStatus.FALLBACK : StageStatus.SKIPPED, why + ", rule-based pick");
        }
    }

    private static void setPhotoStage(Post post, StandoutImageResult result, List<String> photoNotes) {
        String problem = photoNotes.stream()
                .filter(note -> note.startsWith("Photo search failed") || note.startsWith("Unable to draw"))
                .findFirst().orElse(null);
        switch (result) {
            case DISABLED -> post.setPhotoStage(StageStatus.SKIPPED, "image generation is off");
            case NO_STATS -> post.setPhotoStage(StageStatus.SKIPPED, "none of the featured stats can be drawn");
            case NOT_GENERATED -> post.setPhotoStage(StageStatus.FAILED, "the standout image could not be generated"
                    + (problem != null ? " (" + problem + ")" : ""));
            case GENERATED_WITH_PHOTO -> {
                // renderStandout already recorded where the photo came from
            }
            case GENERATED -> {
                if (problem != null) {
                    post.setPhotoStage(StageStatus.FALLBACK, problem + ", used the player base image");
                } else {
                    post.setPhotoStage(StageStatus.DONE, "no photo found, used the player base image");
                }
            }
            case SKIPPED_NO_PHOTO -> {
                String why = problem != null ? problem : "no photo found";
                post.setPhotoStage(problem != null ? StageStatus.FAILED : StageStatus.DONE,
                        why + " and no player base image, add one with \"Use photo URL\"");
            }
        }
    }

    /**
     * Marks the photo, caption and QA stages skipped, for drafts that won't get them.
     */
    private static void skipRemainingStages(Post post, String why) {
        post.setPhotoStage(StageStatus.SKIPPED, why);
        post.setCaptionStage(StageStatus.SKIPPED, why);
        post.setQaStage(StageStatus.SKIPPED, why);
    }

    /**
     * Marks every pending or running stage failed, so a draft never looks like it is still being prepared.
     */
    public static void failUnfinishedStages(Post post, String why) {
        if (post.getEditorStatus() != null && post.getEditorStatus().isUnfinished()) {
            post.setEditorStage(StageStatus.FAILED, why);
        }
        if (post.getPhotoStatus() != null && post.getPhotoStatus().isUnfinished()) {
            post.setPhotoStage(StageStatus.FAILED, why);
        }
        if (post.getCaptionStatus() != null && post.getCaptionStatus().isUnfinished()) {
            post.setCaptionStage(StageStatus.FAILED, why);
        }
        if (post.getQaStatus() != null && post.getQaStatus().isUnfinished()) {
            post.setQaStage(StageStatus.FAILED, why);
        }
    }

    /**
     * Saves a stage change so the review page shows it. A failed save only loses the progress update.
     */
    void save(Post post) {
        try {
            postRepository.save(post);
        } catch (Exception ex) {
            log.atWarn().setMessage("Unable to save draft stage").setCause(ex).addKeyValue("postId", post.getId()).log();
        }
    }

    private List<Post> loadContextPosts(List<Post> newPosts) {
        try {
            Set<Integer> newIds = newPosts.stream().map(Post::getId).collect(Collectors.toSet());
            int limit = Math.max(1, llmProperties.getMaxPostsPerRun()) * 2;
            return postRepository.findByPostedStatusOrderByDateGeneratedDesc(false, PageRequest.of(0, limit)).stream()
                    .filter(post -> !newIds.contains(post.getId()))
                    .filter(post -> post.getPlayer() != null && post.getPlayerMatchPerformanceStats() != null)
                    .filter(post -> !SummaryDraftService.isSummary(post))
                    // Already in a summary, so not suggested for another one
                    .filter(post -> post.getSummaryPostId() == null)
                    .filter(post -> !DraftStatus.REJECTED.equals(post.getDraftStatus()))
                    .toList();
        } catch (Exception ex) {
            log.atWarn().setMessage("Unable to load recent unposted posts for the editor").setCause(ex).log();
            return new ArrayList<>();
        }
    }

    private Map<Integer, String> summaryGroupNotes(List<ValidatedSummaryGroup> groups, List<Post> newPosts) {
        Map<Integer, Post> postsById = new HashMap<>();
        newPosts.forEach(post -> postsById.put(post.getId(), post));
        Map<Integer, String> notes = new HashMap<>();
        for (ValidatedSummaryGroup group : groups) {
            for (Integer postId : group.postIds()) {
                if (!postsById.containsKey(postId)) {
                    continue;
                }
                String note = "Summary group suggestion" + (group.name().isEmpty() ? "" : " '" + group.name() + "'")
                        + ": posts " + group.postIds().stream().map(String::valueOf).collect(Collectors.joining(", "))
                        + (group.reason().isEmpty() ? "" : " - " + group.reason());
                notes.merge(postId, note, (a, b) -> a + " " + b);
            }
        }
        return notes;
    }

    public enum StandoutImageResult {
        DISABLED,
        NO_STATS,
        GENERATED,
        GENERATED_WITH_PHOTO,
        SKIPPED_NO_PHOTO,
        NOT_GENERATED
    }

    /**
     * Generate the standout image on an automatic photo, or on the player standout base image when no photo is found,
     * and add it to the front of the post images. With neither, no standout image is made and the post stays an
     * all-stat post: the generic base image is the stat template, which the white standout text doesn't show on.
     *
     * @param photoNotes filled with notes on the photo search, for the reviewer
     */
    public StandoutImageResult generateStandoutImage(Post post, List<String> featuredStats, List<String> photoNotes) {
        if (!imageGeneratorProperties.isEnabled()) {
            return StandoutImageResult.DISABLED;
        }
        List<StatisticEntryGenerateDto> selectedStats = selectedStats(post, featuredStats);
        if (selectedStats.isEmpty()) {
            return StandoutImageResult.NO_STATS;
        }
        // A photo from the configured photo sources, if one passes the matcher (none by default)
        Optional<PhotoPipelineService.SelectedPhoto> photo = Optional.empty();
        try {
            PhotoPipelineService.AutomaticPhotoSearch search = photoPipelineService.searchAutomaticPhoto(post);
            if (search != null) {
                photo = search.photo();
                photoNotes.addAll(search.notes());
            }
        } catch (Exception ex) {
            log.atWarn().setMessage("Photo pipeline failed, using the base image").setCause(ex).addKeyValue("postId", post.getId()).log();
            photoNotes.add("Photo search failed: " + ex.getMessage());
        }
        if (photo.isPresent()) {
            try {
                renderStandout(post, selectedStats, photo.get());
                return StandoutImageResult.GENERATED_WITH_PHOTO;
            } catch (Exception ex) {
                log.atWarn().setMessage("Unable to generate standout image with photo, using the base image").setCause(ex).addKeyValue("postId", post.getId()).log();
                photoNotes.add("Unable to draw the standout image on the photo found: " + ex.getMessage());
            }
        }
        if (!hasPlayerStandoutBaseImage(post)) {
            log.atInfo().setMessage("No photo and no player standout base image, standout image skipped").addKeyValue("postId", post.getId()).log();
            return StandoutImageResult.SKIPPED_NO_PHOTO;
        }
        try {
            // Only upload the new standout image, the stat images are already uploaded
            post.setImagesFileNames(new ArrayList<>());
            imageGeneratorService.generateStandoutStatsImage(post, selectedStats, null, false);
            amazonS3Service.uploadToS3(post, true);
            post.setPostType(PostType.STANDOUT_STATS_POST);
            return StandoutImageResult.GENERATED;
        } catch (Exception ex) {
            log.atWarn().setMessage("Unable to generate standout image").setCause(ex).addKeyValue("postId", post.getId()).log();
            return StandoutImageResult.NOT_GENERATED;
        }
    }

    private boolean hasPlayerStandoutBaseImage(Post post) {
        try {
            return imageGeneratorService.loadPlayerStandoutBaseImage(post) != null;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Render the standout image on a framed photo, put it first in the post images and record the photo source.
     */
    public void renderStandout(Post post, List<StatisticEntryGenerateDto> selectedStats, PhotoPipelineService.SelectedPhoto photo) throws Exception {
        post.setImagesFileNames(new ArrayList<>());
        imageGeneratorService.generateStandoutStatsImage(post, selectedStats, photo.imageGenParams(), false, photo.image());
        amazonS3Service.uploadToS3(post, true);
        post.setPostType(PostType.STANDOUT_STATS_POST);
        post.setPhotoSourceUrl(truncate(photo.candidate().url(), 2000));
        post.setPhotoSourceName(photo.candidate().sourceName());
        post.setPhotoLicence(photo.candidate().licence() != null ? truncate(photo.candidate().licence(), 500) : null);
        post.setPhotoAccount(photo.candidate().account() != null ? truncate(photo.candidate().account(), 64) : null);
        post.setPhotoPageUrl(photo.candidate().pageUrl() != null ? truncate(photo.candidate().pageUrl(), 2000) : null);
        // Photos from ASK_FIRST accounts or hashtags block approval until the owner says yes
        post.setPhotoPermissionStatus(PhotoPermission.ASK_FIRST.equals(photo.candidate().permission()) ? PhotoPermissionStatus.PENDING : null);
        applyMatchResult(post, photo.matchResult());
        post.setPhotoStage(StageStatus.DONE, "photo from " + (post.getPhotoSourceName() != null ? post.getPhotoSourceName() : "an unknown source"));
    }

    /**
     * Record the player match on the post, flagging it for the reviewer when the confidence is low.
     */
    public void applyMatchResult(Post post, MatchResult matchResult) {
        if (matchResult == null) {
            post.setPhotoMatchConfidence(null);
            post.setPhotoMatchNotes(null);
            post.setPhotoMatchFlagged(null);
            return;
        }
        double threshold = (faceMatchingProperties != null ? faceMatchingProperties : new FaceMatchingProperties()).getConfidentSimilarity();
        post.setPhotoMatchConfidence(matchResult.confidence());
        post.setPhotoMatchNotes(matchResult.reasons() == null ? null
                : truncate(String.join("\n", matchResult.reasons().stream().map(r -> r.replace('\n', ' ')).toList()), 1000));
        post.setPhotoMatchFlagged(matchResult.confidence() < threshold);
    }

    /**
     * Stat entries for the standout image from the featured stat names, skipping null stats.
     */
    public List<StatisticEntryGenerateDto> selectedStats(Post post, List<String> featuredStats) {
        Map<String, Object> stats = StatFieldHelper.nonNullStats(post.getPlayerMatchPerformanceStats());
        List<StatisticEntryGenerateDto> selectedStats = new ArrayList<>();
        for (String statName : featuredStats) {
            Object value = stats.get(statName);
            if (value == null) {
                continue;
            }
            String displayName = statName;
            if (SINGULAR_FIELD_NAMES.containsKey(statName) && "1".equals(value.toString())) {
                displayName = SINGULAR_FIELD_NAMES.get(statName);
            }
            selectedStats.add(new StatisticEntryGenerateDto(displayName, value.toString(), true));
        }
        return selectedStats;
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
