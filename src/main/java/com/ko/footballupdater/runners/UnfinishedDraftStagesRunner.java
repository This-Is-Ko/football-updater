package com.ko.footballupdater.runners;

import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.repositories.PostRepository;
import com.ko.footballupdater.services.PostDraftService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.List;

/**
 * Drafts are prepared in the update run, so at startup nothing can still be preparing one. Any stage left pending or
 * running was cut off by a restart: mark it failed so the review page doesn't wait for it forever.
 */
@Slf4j
@Component
public class UnfinishedDraftStagesRunner implements ApplicationRunner {

    static final String INTERRUPTED = "interrupted, the app restarted while preparing this draft";

    @Autowired
    private PostRepository postRepository;

    @Override
    public void run(ApplicationArguments args) {
        try {
            List<Post> posts = postRepository.findWithAnyStageIn(EnumSet.of(StageStatus.PENDING, StageStatus.RUNNING));
            for (Post post : posts) {
                PostDraftService.failUnfinishedStages(post, INTERRUPTED);
                postRepository.save(post);
            }
            if (!posts.isEmpty()) {
                log.atWarn().setMessage("Marked unfinished draft stages as interrupted").addKeyValue("posts", posts.size()).log();
            }
        } catch (Exception ex) {
            // Startup goes on: the drafts only keep showing as pending
            log.atWarn().setMessage("Unable to check for unfinished draft stages").setCause(ex).log();
        }
    }
}
