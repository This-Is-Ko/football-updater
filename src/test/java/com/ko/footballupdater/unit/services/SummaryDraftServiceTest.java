package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.configuration.SummaryDraftProperties;
import com.ko.footballupdater.exceptions.GenerateSummaryPostException;
import com.ko.footballupdater.llm.models.ValidatedSummaryGroup;
import com.ko.footballupdater.models.CaptionSource;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.PostType;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.services.PostService;
import com.ko.footballupdater.services.SummaryDraftService;
import com.ko.footballupdater.unit.llm.LlmTestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class SummaryDraftServiceTest {

    @InjectMocks
    private SummaryDraftService summaryDraftService;

    @Mock
    private SummaryDraftProperties summaryDraftProperties;

    @Mock
    private PostService postService;

    @Mock
    private PostRepository postRepository;

    private Post post1;
    private Post post2;
    private Post post3;

    @BeforeEach
    public void setup() throws Exception {
        MockitoAnnotations.openMocks(this);
        when(summaryDraftProperties.isEnabled()).thenReturn(true);
        when(summaryDraftProperties.getMaxPosts()).thenReturn(12);
        post1 = pending(LlmTestData.post(1, "Jamie Rivers"));
        post2 = pending(LlmTestData.post(2, "Casey Moor"));
        post3 = pending(LlmTestData.post(3, "Robin Hale"));
        when(postRepository.findById(3)).thenReturn(Optional.of(post3));
        when(postService.buildSummaryPost(anyList(), any())).thenAnswer(invocation -> {
            Post summary = new Post();
            summary.setPostType(PostType.SUMMARY_POST);
            return summary;
        });
        when(postRepository.save(any(Post.class))).thenAnswer(invocation -> {
            Post saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(50);
            }
            return saved;
        });
    }

    private static Post pending(Post post) {
        post.setDraftStatus(DraftStatus.PENDING_REVIEW);
        return post;
    }

    private static ValidatedSummaryGroup group(Integer... postIds) {
        return new ValidatedSummaryGroup("Northfield", List.of(postIds), "Same team");
    }

    @Test
    public void createDrafts_disabled_buildsNothing() throws Exception {
        when(summaryDraftProperties.isEnabled()).thenReturn(false);

        List<Post> created = summaryDraftService.createDrafts(List.of(group(1, 2)), List.of(post1, post2));

        assertTrue(created.isEmpty());
        verify(postService, never()).buildSummaryPost(anyList(), any());
    }

    @Test
    public void createDrafts_group_buildsPendingSummaryAndLinksMembers() throws Exception {
        List<Post> created = summaryDraftService.createDrafts(List.of(group(1, 2, 3)), List.of(post1, post2));

        assertEquals(1, created.size());
        Post summary = created.get(0);
        assertEquals(50, summary.getId());
        assertEquals(DraftStatus.PENDING_REVIEW, summary.getDraftStatus());
        assertEquals(CaptionSource.TEMPLATE, summary.getCaptionSource());
        assertEquals(StageStatus.DONE, summary.getEditorStatus());
        assertEquals(StageStatus.SKIPPED, summary.getPhotoStatus());
        assertEquals(StageStatus.SKIPPED, summary.getQaStatus());
        assertTrue(summary.getLlmReason().contains("'Northfield'"));
        assertTrue(summary.getLlmReason().contains("Jamie Rivers (#1), Casey Moor (#2), Robin Hale (#3)"));
        assertTrue(summary.getLlmReason().contains("Same team"));
        for (Post member : List.of(post1, post2, post3)) {
            assertEquals(50, member.getSummaryPostId());
            assertTrue(member.getLlmReason().contains("In summary draft #50."));
            verify(postRepository).save(member);
        }
        // Posts from this run are used as they are, not loaded again
        verify(postRepository, never()).findById(1);
    }

    @Test
    public void createDrafts_ineligibleMembersLeftOut() throws Exception {
        Post posted = LlmTestData.post(4, "Posted Player");
        posted.setPostedStatus(true);
        Post rejected = LlmTestData.post(5, "Rejected Player");
        rejected.setDraftStatus(DraftStatus.REJECTED);
        Post linked = LlmTestData.post(6, "Linked Player");
        linked.setSummaryPostId(40);
        when(postRepository.findById(4)).thenReturn(Optional.of(posted));
        when(postRepository.findById(5)).thenReturn(Optional.of(rejected));
        when(postRepository.findById(6)).thenReturn(Optional.of(linked));

        summaryDraftService.createDrafts(List.of(group(1, 3, 4, 5, 6, 99)), List.of(post1));

        ArgumentCaptor<List<Post>> members = ArgumentCaptor.forClass(List.class);
        verify(postService).buildSummaryPost(members.capture(), any());
        assertEquals(List.of(post1, post3), members.getValue());
        assertEquals(40, linked.getSummaryPostId());
        assertNull(posted.getSummaryPostId());
    }

    @Test
    public void createDrafts_fewerThanTwoEligible_skipped() throws Exception {
        post3.setPostedStatus(true);

        List<Post> created = summaryDraftService.createDrafts(List.of(group(1, 3)), List.of(post1));

        assertTrue(created.isEmpty());
        verify(postService, never()).buildSummaryPost(anyList(), any());
        assertNull(post1.getSummaryPostId());
    }

    @Test
    public void createDrafts_overCap_keepsFirstPosts() throws Exception {
        when(summaryDraftProperties.getMaxPosts()).thenReturn(2);

        summaryDraftService.createDrafts(List.of(group(1, 2, 3)), List.of(post1, post2));

        ArgumentCaptor<List<Post>> members = ArgumentCaptor.forClass(List.class);
        verify(postService).buildSummaryPost(members.capture(), any());
        assertEquals(List.of(post1, post2), members.getValue());
        assertNull(post3.getSummaryPostId());
    }

    @Test
    public void createDrafts_postInTwoGroups_onlyInFirstSummary() throws Exception {
        Post post4 = pending(LlmTestData.post(4, "Sam Lake"));

        List<Post> created = summaryDraftService.createDrafts(List.of(group(1, 2), group(2, 4)), List.of(post1, post2, post4));

        // The second group has only post 4 left, so it is skipped
        assertEquals(1, created.size());
        assertEquals(50, post2.getSummaryPostId());
        assertNull(post4.getSummaryPostId());
    }

    @Test
    public void createDrafts_buildFails_loggedAndMembersStayUnlinked() throws Exception {
        when(postService.buildSummaryPost(anyList(), any())).thenThrow(new GenerateSummaryPostException("S3 down"));

        List<Post> created = summaryDraftService.createDrafts(List.of(group(1, 2)), List.of(post1, post2));

        assertTrue(created.isEmpty());
        assertNull(post1.getSummaryPostId());
        assertNull(post2.getSummaryPostId());
    }

    @Test
    public void createDrafts_secondGroupStillBuiltAfterFirstFails() throws Exception {
        Post post4 = pending(LlmTestData.post(4, "Sam Lake"));
        Post summary = new Post();
        summary.setPostType(PostType.SUMMARY_POST);
        when(postService.buildSummaryPost(anyList(), any()))
                .thenThrow(new GenerateSummaryPostException("S3 down"))
                .thenReturn(summary);

        List<Post> created = summaryDraftService.createDrafts(List.of(group(1, 2), group(3, 4)), List.of(post1, post2, post4));

        assertEquals(1, created.size());
        assertSame(summary, created.get(0));
        assertEquals(50, post4.getSummaryPostId());
    }
}
