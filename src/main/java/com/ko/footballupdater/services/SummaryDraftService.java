package com.ko.footballupdater.services;

import com.ko.footballupdater.configuration.SummaryDraftProperties;
import com.ko.footballupdater.llm.models.ValidatedSummaryGroup;
import com.ko.footballupdater.models.CaptionSource;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.PostType;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.models.form.ImageGenParams;
import com.ko.footballupdater.repositories.PostRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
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
 * Builds summary drafts for the review queue from the editor's summary groups, and links the player posts
 * to them so they aren't put in another summary or posted twice.
 */
@Slf4j
@Service
public class SummaryDraftService {

    private static final int MIN_POSTS = 2;

    @Autowired
    private SummaryDraftProperties summaryDraftProperties;

    @Autowired
    private PostService postService;

    @Autowired
    private PostRepository postRepository;

    public boolean isEnabled() {
        return summaryDraftProperties.isEnabled();
    }

    /**
     * Build one summary draft per group. A group that fails is logged and skipped, it never stops the run.
     *
     * @param newPosts posts from this run, used in place of loading them again so the caller's copies get the
     *                 summary link (the caller saves them again later)
     * @return the summary drafts created, saved and pending review
     */
    public List<Post> createDrafts(List<ValidatedSummaryGroup> groups, List<Post> newPosts) {
        List<Post> created = new ArrayList<>();
        if (!isEnabled() || groups == null || groups.isEmpty()) {
            return created;
        }
        // A post can be in more than one suggested group, it only goes into the first summary built
        Set<Integer> usedThisRun = new HashSet<>();
        Map<Integer, Post> known = new HashMap<>();
        if (newPosts != null) {
            newPosts.stream().filter(post -> post.getId() != null).forEach(post -> known.put(post.getId(), post));
        }
        for (ValidatedSummaryGroup group : groups) {
            try {
                createDraft(group, usedThisRun, known).ifPresent(created::add);
            } catch (Exception ex) {
                log.atWarn().setMessage("Unable to build summary draft, group skipped").setCause(ex)
                        .addKeyValue("group", group.name()).addKeyValue("postIds", group.postIds()).log();
            }
        }
        if (!created.isEmpty()) {
            log.atInfo().setMessage(String.format("Built %d summary drafts from %d editor groups", created.size(), groups.size())).log();
        }
        return created;
    }

    private Optional<Post> createDraft(ValidatedSummaryGroup group, Set<Integer> usedThisRun, Map<Integer, Post> known) throws Exception {
        List<Post> members = new ArrayList<>();
        for (Integer postId : group.postIds()) {
            if (postId == null || usedThisRun.contains(postId)) {
                continue;
            }
            (known.containsKey(postId) ? Optional.of(known.get(postId)) : postRepository.findById(postId)).filter(SummaryDraftService::isEligible).ifPresent(members::add);
        }
        if (members.size() < MIN_POSTS) {
            log.atInfo().setMessage("Summary group has fewer than " + MIN_POSTS + " eligible posts, skipped")
                    .addKeyValue("group", group.name()).addKeyValue("postIds", group.postIds()).log();
            return Optional.empty();
        }
        int maxPosts = Math.max(MIN_POSTS, summaryDraftProperties.getMaxPosts());
        if (members.size() > maxPosts) {
            log.atInfo().setMessage(String.format("Summary group has %d posts, keeping the first %d", members.size(), maxPosts))
                    .addKeyValue("group", group.name()).log();
            members = new ArrayList<>(members.subList(0, maxPosts));
        }

        Post summary = postService.buildSummaryPost(members, new ImageGenParams());
        summary.setDraftStatus(DraftStatus.PENDING_REVIEW);
        summary.setCaptionSource(CaptionSource.TEMPLATE);
        summary.setEditorStage(StageStatus.DONE, "from editor summary group" + (group.name().isEmpty() ? "" : " '" + group.name() + "'"));
        summary.setPhotoStage(StageStatus.SKIPPED, "default side image");
        summary.setCaptionStage(StageStatus.SKIPPED, "template caption");
        summary.setQaStage(StageStatus.SKIPPED, "not run on summary posts");
        summary.setLlmReason(truncate(summaryReason(group, members), 2000));
        Post saved = postRepository.save(summary);
        Integer summaryId = saved != null && saved.getId() != null ? saved.getId() : summary.getId();
        if (summaryId == null) {
            throw new IllegalStateException("Summary draft was saved without an id");
        }
        summary.setId(summaryId);

        for (Post member : members) {
            member.setSummaryPostId(summaryId);
            String note = "In summary draft #" + summaryId + ".";
            member.setLlmReason(truncate(member.getLlmReason() == null || member.getLlmReason().isBlank()
                    ? note : member.getLlmReason() + " " + note, 2000));
            postRepository.save(member);
            usedThisRun.add(member.getId());
        }
        log.atInfo().setMessage("Built summary draft").addKeyValue("summaryPostId", summaryId)
                .addKeyValue("postIds", members.stream().map(Post::getId).toList()).log();
        return Optional.of(summary);
    }

    /**
     * Unposted, not rejected player posts with match data that aren't in a summary yet.
     */
    static boolean isEligible(Post post) {
        return !post.isPostedStatus()
                && !DraftStatus.REJECTED.equals(post.getDraftStatus())
                && post.getSummaryPostId() == null
                && !isSummary(post)
                && post.getPlayer() != null
                && post.getPlayerMatchPerformanceStats() != null
                && post.getPlayerMatchPerformanceStats().getMatch() != null;
    }

    public static boolean isSummary(Post post) {
        return PostType.SUMMARY_POST.equals(post.getPostType()) || PostType.SUMMARY_WITH_STANDOUT_IMAGE_POST.equals(post.getPostType());
    }

    private static String summaryReason(ValidatedSummaryGroup group, List<Post> members) {
        StringBuilder reason = new StringBuilder("Summary suggested by the editor");
        if (!group.name().isEmpty()) {
            reason.append(" '").append(group.name()).append("'");
        }
        reason.append(": ").append(members.stream()
                .map(post -> post.getPlayer().getName() + " (#" + post.getId() + ")")
                .collect(Collectors.joining(", "))).append(".");
        if (!group.reason().isEmpty()) {
            reason.append(" ").append(group.reason());
        }
        return reason.toString();
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
