package com.ko.footballupdater.models;

import com.ko.footballupdater.converter.StringListConverter;
import com.ko.footballupdater.llm.VisionQaService;
import com.ko.footballupdater.llm.models.QaIssue;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Holds a post related to a player.
 */
@Getter
@Setter
@Entity
@Table(name = "posts")
public class Post {

    @Id
    @GeneratedValue(strategy= GenerationType.AUTO)
    private Integer id;

    /**
     * The type of post.
     * Any null can be assumed as standard ALL_STAT_POST
     */
    @Column
    @Enumerated(EnumType.STRING)
    private PostType postType;

    /**
     * The player associated with the post.
     */
    @ManyToOne
    @JoinColumn(name = "player_id")
    @JdbcTypeCode(SqlTypes.JSON)
    private Player player;

    /**
     * The performance statistics of the player associated with the post.
     */
    @ManyToOne(cascade = CascadeType.ALL)
    @JoinColumn(name = "match_performance_stats_id")
    @JdbcTypeCode(SqlTypes.JSON)
    private PlayerMatchPerformanceStats playerMatchPerformanceStats;

    /**
     * The URLs of images.
     */
    @Convert(converter = StringListConverter.class)
    @Column(name = "image_urls", length = 10000)
    private List<String> imagesUrls;

    /**
     * Temporary storage for URLs used for image searches.
     * Generated for posts view
     */
    @Transient
    @Convert(converter = StringListConverter.class)
    private List<String> imageSearchUrls = new ArrayList<>();

    /**
     * Temporary storage for file names of images.
     */
    @Transient
    @Convert(converter = StringListConverter.class)
    private List<String> imagesFileNames = new ArrayList<>();

    /**
     * The date when the post was generated.
     */
    @NotNull
    private Date dateGenerated = new Date();

    /**
     * Caption of post.
     */
    @Column(name = "caption", length = 5000)
    private String caption;

    /**
     * Indicates whether the post has been posted.
     */
    @NotNull
    private boolean postedStatus;

    /**
     * Approval queue status. Null for posts created before the queue existed.
     */
    @Column
    @Enumerated(EnumType.STRING)
    private DraftStatus draftStatus;

    /**
     * The summary draft this player post was put into, or null. A linked post is never put into another
     * automatic summary, whatever happened to that summary.
     */
    @Column(name = "summary_post_id")
    private Integer summaryPostId;

    /**
     * Why the editor (LLM or rule-based fallback) picked this post type and stats, shown to the reviewer.
     */
    @Column(name = "llm_reason", columnDefinition = "TEXT")
    private String llmReason;

    /**
     * Stat field names the editor chose to feature.
     */
    @Convert(converter = StringListConverter.class)
    @Column(name = "featured_stats", columnDefinition = "TEXT")
    private List<String> featuredStats;

    /**
     * Whether the caption was written by the LLM or the template.
     */
    @Column
    @Enumerated(EnumType.STRING)
    private CaptionSource captionSource;

    /**
     * Vision QA verdict: true if no issues were found, null if QA hasn't run.
     * QA only flags issues for the reviewer, it never blocks approval.
     */
    @Column(name = "qa_passed")
    private Boolean qaPassed;

    /**
     * Vision QA issues as a JSON array of {type, detail}.
     */
    @Column(name = "qa_issues", columnDefinition = "TEXT")
    private String qaIssues;

    @Column(name = "qa_checked_at")
    private Date qaCheckedAt;

    /**
     * Where the standout background photo came from, when a photo was used.
     */
    @Column(name = "photo_source_url", columnDefinition = "TEXT")
    private String photoSourceUrl;

    @Column(name = "photo_source_name", length = 64)
    private String photoSourceName;

    /**
     * Free-text licence or credit for the photo.
     */
    @Column(name = "photo_licence", columnDefinition = "TEXT")
    private String photoLicence;

    /**
     * Instagram username of the photo owner, credited in the caption when the post is approved.
     */
    @Column(name = "photo_account", length = 64)
    private String photoAccount;

    /**
     * Page the photo was found on, like the Instagram post, for the reviewer.
     */
    @Column(name = "photo_page_url", columnDefinition = "TEXT")
    private String photoPageUrl;

    /**
     * PENDING while the photo owner still has to be asked, which blocks approval.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "photo_permission_status", length = 16)
    private PhotoPermissionStatus photoPermissionStatus;

    /**
     * How sure the player matcher was that the photo shows the player, 0 to 1.
     */
    @Column(name = "photo_match_confidence")
    private Double photoMatchConfidence;

    /**
     * The matcher's reasons, one per line.
     */
    @Column(name = "photo_match_notes", columnDefinition = "TEXT")
    private String photoMatchNotes;

    /**
     * True when the match was below photo.face.confident-similarity, so the reviewer should check the player.
     */
    @Column(name = "photo_match_flagged")
    private Boolean photoMatchFlagged;

    /**
     * Nonce of the current phone review link for this draft. A link only works while its nonce matches,
     * so clearing or replacing this value makes earlier links unusable.
     */
    @Column(name = "review_link_nonce", length = 64)
    private String reviewLinkNonce;

    /**
     * Draft preparation stages, null on drafts made before stages were tracked. Each note says why a stage
     * was skipped, fell back or failed. Results stay in the stage's own fields (captionSource, qaPassed, ...).
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "editor_status", length = 16)
    private StageStatus editorStatus;

    @Column(name = "editor_note", columnDefinition = "TEXT")
    private String editorNote;

    @Enumerated(EnumType.STRING)
    @Column(name = "photo_status", length = 16)
    private StageStatus photoStatus;

    @Column(name = "photo_note", columnDefinition = "TEXT")
    private String photoNote;

    @Enumerated(EnumType.STRING)
    @Column(name = "caption_status", length = 16)
    private StageStatus captionStatus;

    @Column(name = "caption_note", columnDefinition = "TEXT")
    private String captionNote;

    @Enumerated(EnumType.STRING)
    @Column(name = "qa_status", length = 16)
    private StageStatus qaStatus;

    @Column(name = "qa_note", columnDefinition = "TEXT")
    private String qaNote;

    /**
     * Times a later photo search ran on this draft (the scheduled re-scan).
     */
    @Column(name = "photo_rescan_count")
    private Integer photoRescanCount;

    @Column(name = "photo_last_rescan_at")
    private Date photoLastRescanAt;

    /**
     * When a later photo search replaced the draft's photo with a better one, null if it never did.
     */
    @Column(name = "photo_upgraded_at")
    private Date photoUpgradedAt;

    /**
     * Keys of photos the matcher already turned down for this draft, space separated, so later searches skip them.
     */
    @Column(name = "photo_rescan_seen", columnDefinition = "TEXT")
    private String photoRescanSeen;

    public Post() {
    }

    public Post(PostType postType, Player player) {
        this.postType = postType;
        this.player = player;
    }

    public Post(PostType postType, Player player, PlayerMatchPerformanceStats playerMatchPerformanceStats) {
        this.postType = postType;
        this.player = player;
        this.playerMatchPerformanceStats = playerMatchPerformanceStats;
    }

    public Post(Integer id, boolean postedStatus) {
        this.id = id;
        this.postedStatus = postedStatus;
    }

    public Post(Player player, List<String> imagesUrls) {
        this.player = player;
        this.imagesUrls = imagesUrls;
        this.postedStatus = false;
    }

    public List<String> getFeaturedStats() {
        if (featuredStats == null) {
            return new ArrayList<>();
        }
        // The converter turns an empty column into a single empty string
        return featuredStats.stream().filter(stat -> stat != null && !stat.isBlank()).toList();
    }

    /**
     * True when the first image is a generated standout image, so posting one image posts the standout alone.
     */
    public boolean isStandoutImageFirst() {
        return imagesUrls != null && !imagesUrls.isEmpty() && imagesUrls.get(0) != null
                && imagesUrls.get(0).contains("_standout_stat_image_");
    }

    /**
     * True while the photo owner still has to be asked, which blocks approval.
     */
    public boolean isPhotoPermissionPending() {
        return PhotoPermissionStatus.PENDING.equals(photoPermissionStatus);
    }

    /**
     * A message for the reviewer to send the photo owner asking to use the photo.
     */
    public String getPhotoPermissionMessage() {
        String greeting = photoAccount != null ? "Hi @" + photoAccount + "!" : "Hi!";
        String subject = player != null ? "your photo of " + player.getName() : "your photo";
        Match match = playerMatchPerformanceStats != null ? playerMatchPerformanceStats.getMatch() : null;
        String from = match != null && match.getHomeTeamName() != null && match.getAwayTeamName() != null
                ? " from " + match.getHomeTeamName() + " vs " + match.getAwayTeamName() : "";
        String credit = photoAccount != null ? "We'll credit you as \uD83D\uDCF8 @" + photoAccount + "." : "We'll credit you in the caption.";
        return greeting + " We love " + subject + from + ". Would you be happy for us to use it in a post on our page? "
                + credit + " Thank you!";
    }

    /**
     * QA issues for display, parsed from {@link #qaIssues}.
     */
    public List<QaIssue> getQaIssueList() {
        return VisionQaService.parseIssues(qaIssues);
    }

    /**
     * Marks where the automatic photo search notes start in {@link #llmReason}.
     */
    public static final String PHOTO_SEARCH_MARKER = " Photo search: ";

    /**
     * The editor reason without the photo search notes, for display.
     */
    public String getLlmReasonSummary() {
        if (llmReason == null) {
            return null;
        }
        int index = llmReason.indexOf(PHOTO_SEARCH_MARKER);
        return index < 0 ? llmReason : llmReason.substring(0, index).trim();
    }

    /**
     * Notes on the automatic photo search (sources, accounts read, rejected photos), for display.
     */
    public List<String> getPhotoSearchNoteList() {
        if (llmReason == null) {
            return new ArrayList<>();
        }
        int index = llmReason.indexOf(PHOTO_SEARCH_MARKER);
        if (index < 0) {
            return new ArrayList<>();
        }
        String notes = llmReason.substring(index + PHOTO_SEARCH_MARKER.length()).trim();
        if (notes.endsWith(".")) {
            notes = notes.substring(0, notes.length() - 1);
        }
        return java.util.Arrays.stream(notes.split("; ")).map(String::trim).filter(note -> !note.isEmpty()).toList();
    }

    /**
     * Matcher reasons for display, from {@link #photoMatchNotes}.
     */
    public List<String> getPhotoMatchNoteList() {
        if (photoMatchNotes == null || photoMatchNotes.isBlank()) {
            return new ArrayList<>();
        }
        return photoMatchNotes.lines().filter(line -> !line.isBlank()).toList();
    }

    public void setEditorStage(StageStatus status, String note) {
        this.editorStatus = status;
        this.editorNote = DraftStages.note(note);
    }

    public void setPhotoStage(StageStatus status, String note) {
        this.photoStatus = status;
        this.photoNote = DraftStages.note(note);
    }

    public void setCaptionStage(StageStatus status, String note) {
        this.captionStatus = status;
        this.captionNote = DraftStages.note(note);
    }

    public void setQaStage(StageStatus status, String note) {
        this.qaStatus = status;
        this.qaNote = DraftStages.note(note);
    }

    /**
     * True while any preparation stage is pending or running. Review actions wait until it's false.
     */
    public boolean isProcessing() {
        return DraftStages.isProcessing(this);
    }

    /**
     * The first stage still pending or running, like "Vision QA", or null.
     */
    public String getWaitingFor() {
        return DraftStages.waitingFor(this);
    }

    /**
     * One badge per preparation stage, for the review pages.
     */
    public List<DraftStages.StageBadge> getStageBadges() {
        return DraftStages.badges(this);
    }

    /**
     * Overall state of the draft for the review pages.
     */
    public DraftStages.StageBadge getDraftStateBadge() {
        return DraftStages.draftState(this);
    }

    /**
     * True when "Retry failed stages" has something to run: a stage failed or fell back and the draft isn't being
     * prepared.
     */
    public boolean isRetryFailedAvailable() {
        return DraftStages.canRetry(this, RetryStage.FAILED);
    }

    public List<String> getImagesUrls() {
        if (imagesUrls == null) {
            imagesUrls = new ArrayList<>();
        }
        return imagesUrls;
    }
}
