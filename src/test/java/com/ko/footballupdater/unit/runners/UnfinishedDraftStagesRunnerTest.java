package com.ko.footballupdater.unit.runners;

import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.runners.UnfinishedDraftStagesRunner;
import com.ko.footballupdater.unit.llm.LlmTestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class UnfinishedDraftStagesRunnerTest {

    @InjectMocks
    private UnfinishedDraftStagesRunner runner;

    @Mock
    private PostRepository postRepository;

    @BeforeEach
    public void setup() {
        MockitoAnnotations.openMocks(this);
    }

    @Test
    public void run_unfinishedStagesMarkedInterrupted_finishedOnesKept() {
        Post post = LlmTestData.post(1, "Jamie Rivers");
        post.setEditorStage(StageStatus.DONE, null);
        post.setPhotoStage(StageStatus.SKIPPED, "not a standout pick");
        post.setCaptionStage(StageStatus.RUNNING, null);
        post.setQaStage(StageStatus.PENDING, null);
        when(postRepository.findWithAnyStageIn(EnumSet.of(StageStatus.PENDING, StageStatus.RUNNING))).thenReturn(List.of(post));

        runner.run(null);

        assertEquals(StageStatus.DONE, post.getEditorStatus());
        assertNull(post.getEditorNote());
        assertEquals("not a standout pick", post.getPhotoNote());
        assertEquals(StageStatus.FAILED, post.getCaptionStatus());
        assertEquals(StageStatus.FAILED, post.getQaStatus());
        assertEquals("interrupted, the app restarted while preparing this draft", post.getQaNote());
        assertFalse(post.isProcessing());
        verify(postRepository).save(post);
    }

    @Test
    public void run_queryFails_startupContinues() {
        when(postRepository.findWithAnyStageIn(any())).thenThrow(new RuntimeException("missing column"));

        runner.run(null);
    }
}
