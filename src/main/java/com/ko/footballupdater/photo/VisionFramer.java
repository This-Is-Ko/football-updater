package com.ko.footballupdater.photo;

import com.ko.footballupdater.configuration.LlmProperties;
import com.ko.footballupdater.llm.LlmClient;
import com.ko.footballupdater.models.form.ImageGenParams;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.awt.image.BufferedImage;
import java.util.List;

/**
 * Asks the vision model where the main subject is and frames around it, then shows it the crop and moves it
 * while the main player's head is cut off.
 * Falls back to {@link CenterFramer} when the LLM is disabled or returns anything invalid.
 */
@Slf4j
@Component
public class VisionFramer implements Framer {

    public static final String NAME = "VISION";

    static final String SYSTEM_PROMPT = """
            You locate the main subject in football photos so they can be cropped to a square.
            The main subject is the most prominent footballer, usually in focus and nearest the camera.
            Return the bounding box around their whole visible body as fractions of the image width and height
            (0 to 1, origin top left). Set subjectFound to false if there is no clear main subject.
            """;

    static final String CHECK_PROMPT = """
            You check square crops of football photos before they are used as a post background.
            Look at the main player: the most prominent footballer, usually in focus and nearest the camera.
            Set headInFrame to true only when their whole head, from the top of the hair to the chin, is inside the image.
            If any part of their head is cut off, set headInFrame to false and cutEdge to the edge that cuts it
            (TOP, BOTTOM, LEFT or RIGHT). Otherwise set cutEdge to NONE.
            """;

    /** How many times the crop is moved after the check says the head is cut off. */
    static final int MAX_CORRECTIONS = 2;

    /** How far each correction moves the crop, as a fraction of the crop's side. */
    static final double NUDGE_FRACTION = 0.15;

    @Autowired
    private LlmClient llmClient;

    @Autowired
    private LlmProperties llmProperties;

    @Autowired
    private CenterFramer centerFramer;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public ImageGenParams frame(BufferedImage image, int targetSize) {
        if (!llmClient.isEnabled()) {
            return centerFramer.frame(image, targetSize);
        }
        if (!llmProperties.isVisionEnabled()) {
            log.atInfo().setMessage("Vision is disabled (llm.visionEnabled=false), centering the photo instead").log();
            return centerFramer.frame(image, targetSize);
        }
        ImageGenParams params;
        try {
            SubjectBoxResponse box = llmClient.generateStructured(llmProperties.getVisionModel(), SYSTEM_PROMPT,
                    "Find the main subject in this photo.", List.of(VisionImages.toJpeg(image)), SubjectBoxResponse.class);
            if (isValid(box)) {
                double xMin = box.xMin() * image.getWidth();
                double xMax = box.xMax() * image.getWidth();
                double yMin = box.yMin() * image.getHeight();
                double yMax = box.yMax() * image.getHeight();
                params = FramingMath.frameAround(image.getWidth(), image.getHeight(), (xMin + xMax) / 2, (yMin + yMax) / 2, yMin);
            } else {
                log.atInfo().setMessage("Vision framer returned no valid subject box, centering instead").log();
                params = centerFramer.frame(image, targetSize);
            }
        } catch (Exception ex) {
            log.atWarn().setMessage("Vision framer failed, centering instead").setCause(ex).log();
            return centerFramer.frame(image, targetSize);
        }
        return checkCrop(image, params);
    }

    /**
     * Show the model the square it will get and move the window while it says the main player's head is cut off,
     * at most {@link #MAX_CORRECTIONS} times. The bounding box alone is often off by enough to clip heads.
     * A failed or unclear check keeps the current crop.
     */
    ImageGenParams checkCrop(BufferedImage image, ImageGenParams params) {
        if (image.getWidth() == image.getHeight()) {
            return params;
        }
        for (int attempt = 0; attempt <= MAX_CORRECTIONS; attempt++) {
            CropCheckResponse check;
            try {
                check = llmClient.generateStructured(llmProperties.getVisionModel(), CHECK_PROMPT,
                        "Is the main player's head fully inside this square crop?",
                        List.of(VisionImages.toJpeg(FramingMath.crop(image, params))), CropCheckResponse.class);
            } catch (Exception ex) {
                log.atWarn().setMessage("Crop check failed, keeping the crop").setCause(ex).log();
                return params;
            }
            if (check == null || !Boolean.FALSE.equals(check.headInFrame()) || check.cutEdge() == null
                    || check.cutEdge() == CropCheckResponse.CropEdge.NONE) {
                return params;
            }
            if (attempt == MAX_CORRECTIONS) {
                log.atInfo().setMessage("Crop check still sees the head cut at the " + check.cutEdge() + " edge after "
                        + MAX_CORRECTIONS + " corrections, keeping the last crop").log();
                return params;
            }
            ImageGenParams moved = FramingMath.nudge(image.getWidth(), image.getHeight(), params, check.cutEdge(), NUDGE_FRACTION);
            if (moved == null) {
                log.atInfo().setMessage("Crop check sees the head cut at the " + check.cutEdge()
                        + " edge but the crop cannot move that way, keeping it").log();
                return params;
            }
            log.atInfo().setMessage("Crop check sees the head cut at the " + check.cutEdge() + " edge, moving the crop").log();
            params = moved;
        }
        return params;
    }

    static boolean isValid(SubjectBoxResponse box) {
        if (box == null || !Boolean.TRUE.equals(box.subjectFound())
                || box.xMin() == null || box.xMax() == null || box.yMin() == null || box.yMax() == null) {
            return false;
        }
        return inRange(box.xMin()) && inRange(box.xMax()) && inRange(box.yMin()) && inRange(box.yMax())
                && box.xMin() < box.xMax() && box.yMin() < box.yMax();
    }

    private static boolean inRange(double value) {
        return !Double.isNaN(value) && value >= 0 && value <= 1;
    }
}
