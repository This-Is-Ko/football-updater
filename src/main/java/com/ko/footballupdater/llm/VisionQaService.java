package com.ko.footballupdater.llm;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.configuration.LlmProperties;
import com.ko.footballupdater.llm.models.QaIssue;
import com.ko.footballupdater.llm.models.QaIssueType;
import com.ko.footballupdater.llm.models.QaVerdict;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.StageStatus;
import com.ko.footballupdater.photo.ImageFetcher;
import com.ko.footballupdater.photo.VisionImages;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.net.URI;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Checks a draft's rendered images and caption with the vision model and stores the verdict on the post.
 * It only flags problems for the reviewer: it never blocks approval or changes the post's images or caption.
 */
@Slf4j
@Service
public class VisionQaService {

    static final int MAX_IMAGES = 10;

    /** Longest issue detail kept; longer ones are cut at a word and end with an ellipsis. */
    static final int MAX_DETAIL_LENGTH = 1000;

    /** Size of the posts.qa_issues column (VARCHAR(4000) in photo_pipeline.sql). */
    static final int MAX_STORED_LENGTH = 4000;

    static final String SYSTEM_PROMPT = """
            You check Instagram posts for a football stats account before a human reviewer publishes them.
            You get the post's images in order (image 1 is the first slide) and its caption and stats.
            Report only real, visible problems:
            - TEXT_OVERFLOW: text cut off at an edge, overlapping other text, or unreadable on the background.
            - FACE_CLIPPED: a player's face or head cut off by the crop, including the top of the head or hair cut by the top edge.
            - STAT_CAPTION_MISMATCH: the caption states something the images or stats contradict.
            - LOW_QUALITY: blurry, pixelated or badly stretched images.
            - WATERMARK: a visible watermark or another publisher's logo.
            - OTHER: anything else a reviewer must see before publishing.
            Do not judge the player's age, how old the photo is, or whether the player looks like the named player.
            Do not judge hashtags, team nicknames or @mentions: the account sets them for each team.
            Only report a caption mismatch when the images or the stats you were given contradict it, not from your own knowledge.
            Keep each issue's detail to one or two short sentences: say what is wrong and where.
            Set pass to true only when there are no issues.
            """;

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final Pattern HASHTAG_PATTERN = Pattern.compile("#[\\p{L}\\p{N}_]+");

    @Autowired
    private LlmClient llmClient;

    @Autowired
    private LlmProperties llmProperties;

    @Autowired
    private ImageGeneratorProperties imageGeneratorProperties;

    @Autowired
    private ImageFetcher imageFetcher;

    /**
     * Run QA and store the verdict and the QA stage on the post (not saved). Skipped when the LLM or vision is off.
     * On failure the verdict fields are cleared and the stage is FAILED with the error.
     */
    public void review(Post post) {
        if (!llmClient.isEnabled()) {
            post.setQaStage(StageStatus.SKIPPED, "LLM is off");
            return;
        }
        if (!llmProperties.isVisionEnabled()) {
            log.atInfo().setMessage("Vision QA skipped, vision is disabled (llm.visionEnabled=false)").addKeyValue("postId", post.getId()).log();
            post.setQaStage(StageStatus.SKIPPED, "vision is off (llm.visionEnabled=false)");
            return;
        }
        try {
            List<LlmClient.LlmImage> images = loadImages(post);
            if (images.isEmpty()) {
                log.atInfo().setMessage("No images to QA").addKeyValue("postId", post.getId()).log();
                clear(post);
                post.setQaStage(StageStatus.SKIPPED, "no images to check");
                return;
            }
            Map<String, Object> postData = PostPromptFormatter.describePost(post, true);
            postData.remove("isNew");
            postData.put("caption", withoutHashtags(post.getCaption()));
            String userPrompt = "Check this post. There are " + images.size() + " images.\n" + PostPromptFormatter.toJson(postData);

            QaVerdict verdict = llmClient.generateStructured(llmProperties.getVisionModel(), SYSTEM_PROMPT, userPrompt, images, QaVerdict.class);
            List<QaIssue> issues = normalise(verdict);
            post.setQaPassed(issues.isEmpty() && verdict != null && !Boolean.FALSE.equals(verdict.pass()));
            post.setQaIssues(OBJECT_MAPPER.writeValueAsString(issues));
            post.setQaCheckedAt(new Date());
            post.setQaStage(StageStatus.DONE, null);
            log.atInfo().setMessage("Vision QA " + (post.getQaPassed() ? "passed" : "flagged " + issues.size() + " issues")).addKeyValue("postId", post.getId()).log();
        } catch (Exception ex) {
            log.atWarn().setMessage("Vision QA failed").setCause(ex).addKeyValue("postId", post.getId()).log();
            clear(post);
            post.setQaStage(StageStatus.FAILED, "QA call failed: " + ex.getMessage());
        }
    }

    /**
     * The caption without its hashtags. They come from the team's configured hashtags, not from the stats,
     * so QA has nothing to check them against and only guesses (e.g. it called #tillies a club nickname).
     */
    public static String withoutHashtags(String caption) {
        if (caption == null) {
            return null;
        }
        return HASHTAG_PATTERN.matcher(caption).replaceAll("").replaceAll("[ \\t]+\\n", "\n").replaceAll("[ \\t]{2,}", " ").strip();
    }

    static List<QaIssue> normalise(QaVerdict verdict) {
        List<QaIssue> issues = normalise(verdict, MAX_DETAIL_LENGTH);
        int stored = jsonLength(issues);
        if (stored > MAX_STORED_LENGTH) {
            // The qa_issues column is VARCHAR(4000): share the room between the issues instead of failing the save.
            int perIssue = Math.max(80, MAX_DETAIL_LENGTH * (MAX_STORED_LENGTH - 200) / stored);
            issues = normalise(verdict, perIssue);
        }
        return issues;
    }

    private static List<QaIssue> normalise(QaVerdict verdict, int maxDetailLength) {
        List<QaIssue> issues = new ArrayList<>();
        if (verdict == null || verdict.issues() == null) {
            return issues;
        }
        for (QaIssue issue : verdict.issues()) {
            if (issue == null) {
                continue;
            }
            String detail = shorten(issue.detail() != null ? issue.detail().trim() : "", maxDetailLength);
            issues.add(new QaIssue(issue.type() != null ? issue.type() : QaIssueType.OTHER, detail));
        }
        return issues;
    }

    /** Cuts text longer than maxLength at the last word that fits and adds an ellipsis. */
    static String shorten(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        int cut = text.lastIndexOf(' ', maxLength - 1);
        return text.substring(0, cut > maxLength / 2 ? cut : maxLength - 1).trim() + "…";
    }

    private static int jsonLength(List<QaIssue> issues) {
        try {
            return OBJECT_MAPPER.writeValueAsString(issues).length();
        } catch (Exception ex) {
            return 0;
        }
    }

    private static void clear(Post post) {
        post.setQaPassed(null);
        post.setQaIssues(null);
        post.setQaCheckedAt(null);
    }

    /**
     * The post's images in order, from the local output folder when the file is there, otherwise downloaded.
     */
    List<LlmClient.LlmImage> loadImages(Post post) throws Exception {
        List<LlmClient.LlmImage> images = new ArrayList<>();
        for (String url : post.getImagesUrls().stream().limit(MAX_IMAGES).toList()) {
            BufferedImage image = null;
            String fileName = fileName(url);
            if (fileName != null && imageGeneratorProperties.getOutputPath() != null) {
                File local = new File(imageGeneratorProperties.getOutputPath(), fileName);
                if (local.isFile()) {
                    image = ImageIO.read(local);
                }
            }
            if (image == null) {
                image = imageFetcher.fetchImage(url);
            }
            images.add(VisionImages.toJpeg(image));
        }
        return images;
    }

    private static String fileName(String url) {
        try {
            String path = URI.create(url).getPath();
            if (path == null || path.isEmpty()) {
                return null;
            }
            String name = path.substring(path.lastIndexOf('/') + 1);
            return name.isEmpty() || name.contains("..") || name.contains("\\") ? null : name;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public static List<QaIssue> parseIssues(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return List.of(OBJECT_MAPPER.readValue(json, QaIssue[].class));
        } catch (JsonProcessingException ex) {
            return List.of(new QaIssue(QaIssueType.OTHER, "Unreadable QA result"));
        }
    }
}
