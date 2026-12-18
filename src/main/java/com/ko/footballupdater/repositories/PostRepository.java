package com.ko.footballupdater.repositories;

import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.StageStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

@Transactional
public interface PostRepository extends CrudRepository<Post, Integer> {

    List<Post> findAllByOrderByDateGeneratedDesc();

    List<Post> findAllByOrderByDateGeneratedDesc(Pageable pageable);

    List<Post> findAllByOrderByDateGeneratedAsc(Pageable pageable);

    List<Post> findByPostedStatus(boolean postedStatus);

    List<Post> findByPostedStatusOrderByDateGeneratedDesc(boolean postedStatus, Pageable pageable);

    List<Post> findByDraftStatusOrderByDateGeneratedDesc(DraftStatus draftStatus, Pageable pageable);

    List<Post> findByDraftStatusOrderByDateGeneratedAsc(DraftStatus draftStatus, Pageable pageable);

    /**
     * Player posts put into the given summary post.
     */
    List<Post> findBySummaryPostId(Integer summaryPostId);

    /**
     * Posts with any preparation stage in the given statuses, used to find drafts left unfinished by a restart.
     */
    @Query("select p from Post p where p.editorStatus in :statuses or p.photoStatus in :statuses"
            + " or p.captionStatus in :statuses or p.qaStatus in :statuses")
    List<Post> findWithAnyStageIn(@Param("statuses") Collection<StageStatus> statuses);

    @Modifying
    @Query("update Post p set p.postedStatus = :postedStatus where p.id = :id")
    void updatePostSetPostedStatusForId(@Param("postedStatus") boolean postedStatus, @Param("id") int id);
}
