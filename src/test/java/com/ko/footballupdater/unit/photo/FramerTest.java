package com.ko.footballupdater.unit.photo;

import com.ko.footballupdater.configuration.LlmProperties;
import com.ko.footballupdater.llm.LlmException;
import com.ko.footballupdater.models.form.HorizontalTranslation;
import com.ko.footballupdater.models.form.ImageGenParams;
import com.ko.footballupdater.models.form.VerticalTranslation;
import com.ko.footballupdater.photo.CenterFramer;
import com.ko.footballupdater.photo.CropCheckResponse;
import com.ko.footballupdater.photo.FramingMath;
import com.ko.footballupdater.photo.SubjectBoxResponse;
import com.ko.footballupdater.photo.VisionFramer;
import com.ko.footballupdater.unit.llm.StubLlmClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FramerTest {

    private final CenterFramer centerFramer = new CenterFramer();
    private VisionFramer visionFramer;
    private StubLlmClient llmClient;

    @BeforeEach
    public void setup() {
        llmClient = new StubLlmClient();
        LlmProperties llmProperties = new LlmProperties();
        visionFramer = new VisionFramer();
        ReflectionTestUtils.setField(visionFramer, "llmClient", llmClient);
        ReflectionTestUtils.setField(visionFramer, "llmProperties", llmProperties);
        ReflectionTestUtils.setField(visionFramer, "centerFramer", centerFramer);
    }

    private static final CropCheckResponse HEAD_IN_FRAME = new CropCheckResponse(true, CropCheckResponse.CropEdge.NONE);

    private static BufferedImage image(int width, int height) {
        return new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    }

    @Test
    public void center_landscape_cropsMiddleSquare() {
        ImageGenParams params = centerFramer.frame(image(2000, 1000), 1000);

        assertEquals(HorizontalTranslation.LEFT, params.getImageHorizontalTranslation());
        assertEquals(500, params.getImageHorizontalOffset());
        assertTrue(params.getForceScaleImage());
    }

    @Test
    public void center_portrait_cropsMiddleSquare() {
        ImageGenParams params = centerFramer.frame(image(1000, 1600), 1000);

        assertEquals(VerticalTranslation.TOP, params.getImageVerticalTranslation());
        assertEquals(300, params.getImageVerticalOffset());
    }

    @Test
    public void center_square_noTranslation() {
        ImageGenParams params = centerFramer.frame(image(800, 800), 1000);

        assertEquals(HorizontalTranslation.NONE, params.getImageHorizontalTranslation());
        assertEquals(VerticalTranslation.NONE, params.getImageVerticalTranslation());
    }

    @Test
    public void framingMath_offsetsClampedToImageBounds() {
        assertEquals(0, FramingMath.frameAround(2000, 1000, 100, 500, null).getImageHorizontalOffset());
        assertEquals(1000, FramingMath.frameAround(2000, 1000, 1990, 500, null).getImageHorizontalOffset());
        assertEquals(0, FramingMath.frameAround(1000, 2000, 500, 50, null).getImageVerticalOffset());
        assertEquals(1000, FramingMath.frameAround(1000, 2000, 500, 1990, null).getImageVerticalOffset());
    }

    @Test
    public void framingMath_portraitKeepsTopOfSubjectInFrame() {
        // Centre of a tall subject would put the window at 900, cutting off the head at 400
        ImageGenParams params = FramingMath.frameAround(1000, 3000, 500, 1400, 400.0);

        assertEquals(350, params.getImageVerticalOffset());
    }

    @Test
    public void vision_validBox_framesAroundSubject() {
        // Subject on the right of a 2000x1000 photo, centre x = 1600
        llmClient.thenReturn(new SubjectBoxResponse(true, 0.7, 0.1, 0.9, 0.9));

        ImageGenParams params = visionFramer.frame(image(2000, 1000), 1000);

        assertEquals(HorizontalTranslation.LEFT, params.getImageHorizontalTranslation());
        assertEquals(1000, params.getImageHorizontalOffset());
        StubLlmClient.Call call = llmClient.calls.get(0);
        assertEquals("claude-opus-5-5", call.model());
        assertEquals(1, call.images().size());
        assertEquals("image/jpeg", call.images().get(0).mediaType());
        assertEquals(SubjectBoxResponse.class, call.responseType());
    }

    @Test
    public void vision_subjectLeftOfCentre_offsetFollowsSubject() {
        llmClient.thenReturn(new SubjectBoxResponse(true, 0.3, 0.1, 0.5, 0.9));

        // centre x = 800, window 1000 wide, offset 300
        assertEquals(300, visionFramer.frame(image(2000, 1000), 1000).getImageHorizontalOffset());
    }

    @Test
    public void vision_invalidBoxes_fallBackToCenter() {
        SubjectBoxResponse[] boxes = {
                new SubjectBoxResponse(false, 0.1, 0.1, 0.2, 0.2),
                new SubjectBoxResponse(true, 0.8, 0.1, 0.2, 0.9),
                new SubjectBoxResponse(true, -0.5, 0.1, 1.5, 0.9),
                new SubjectBoxResponse(true, null, 0.1, 0.5, 0.9)};

        for (SubjectBoxResponse box : boxes) {
            llmClient.thenReturn(box).thenReturn(HEAD_IN_FRAME);
            assertEquals(500, visionFramer.frame(image(2000, 1000), 1000).getImageHorizontalOffset());
        }
    }

    @Test
    public void vision_checkSeesHeadCutAtTop_movesCropUp() {
        // Portrait 1000x2000, box centred low so the window starts at 700
        llmClient.thenReturn(new SubjectBoxResponse(true, 0.2, 0.6, 0.8, 0.6000001))
                .thenReturn(new CropCheckResponse(false, CropCheckResponse.CropEdge.TOP))
                .thenReturn(HEAD_IN_FRAME);

        ImageGenParams params = visionFramer.frame(image(1000, 2000), 1000);

        // Each correction moves 15% of the 1000px window
        assertEquals(VerticalTranslation.TOP, params.getImageVerticalTranslation());
        assertEquals(3, llmClient.calls.size());
        assertEquals(CropCheckResponse.class, llmClient.calls.get(1).responseType());
        assertEquals(1, llmClient.calls.get(1).images().size());
        int first = FramingMath.frameAround(1000, 2000, 500, 1200, 1200.0).getImageVerticalOffset();
        assertEquals(first - 150, params.getImageVerticalOffset());
    }

    @Test
    public void vision_checkStillCut_stopsAfterMaxCorrections() {
        llmClient.thenReturn(new SubjectBoxResponse(true, 0.2, 0.6, 0.8, 0.9));
        for (int i = 0; i < 5; i++) {
            llmClient.thenReturn(new CropCheckResponse(false, CropCheckResponse.CropEdge.TOP));
        }

        ImageGenParams params = visionFramer.frame(image(1000, 3000), 1000);

        // One box call and three checks: the first crop and two corrections
        assertEquals(4, llmClient.calls.size());
        int first = FramingMath.frameAround(1000, 3000, 500, 2250, 1800.0).getImageVerticalOffset();
        assertEquals(first - 300, params.getImageVerticalOffset());
    }

    @Test
    public void vision_checkCutOnFixedAxis_keepsCrop() {
        // Landscape crops can only move sideways, a head cut at the top cannot be fixed by moving
        llmClient.thenReturn(new SubjectBoxResponse(true, 0.3, 0.1, 0.5, 0.9))
                .thenReturn(new CropCheckResponse(false, CropCheckResponse.CropEdge.TOP));

        assertEquals(300, visionFramer.frame(image(2000, 1000), 1000).getImageHorizontalOffset());
        assertEquals(2, llmClient.calls.size());
    }

    @Test
    public void vision_checkCutAtLeft_movesCropLeft() {
        llmClient.thenReturn(new SubjectBoxResponse(true, 0.3, 0.1, 0.5, 0.9))
                .thenReturn(new CropCheckResponse(false, CropCheckResponse.CropEdge.LEFT))
                .thenReturn(HEAD_IN_FRAME);

        // 300 minus 15% of the 1000px window
        assertEquals(150, visionFramer.frame(image(2000, 1000), 1000).getImageHorizontalOffset());
    }

    @Test
    public void vision_checkFails_keepsCrop() {
        llmClient.thenReturn(new SubjectBoxResponse(true, 0.3, 0.1, 0.5, 0.9))
                .thenThrow(new LlmException("overloaded"));

        assertEquals(300, visionFramer.frame(image(2000, 1000), 1000).getImageHorizontalOffset());
    }

    @Test
    public void framingMath_crop_returnsVisibleSquare() {
        BufferedImage portrait = image(1000, 2000);
        portrait.setRGB(10, 450, 0xFF0000);
        ImageGenParams params = FramingMath.frameAround(1000, 2000, 500, 900, null);

        BufferedImage crop = FramingMath.crop(portrait, params);

        assertEquals(400, params.getImageVerticalOffset());
        assertEquals(1000, crop.getWidth());
        assertEquals(1000, crop.getHeight());
        assertEquals(0xFF0000, crop.getRGB(10, 50) & 0xFFFFFF);
    }

    @Test
    public void framingMath_nudge_clampsAndRejectsImpossibleMoves() {
        ImageGenParams top = FramingMath.frameAround(1000, 2000, 500, 500, null);
        assertEquals(0, top.getImageVerticalOffset());
        assertNull(FramingMath.nudge(1000, 2000, top, CropCheckResponse.CropEdge.TOP, 0.15));
        assertNull(FramingMath.nudge(1000, 2000, top, CropCheckResponse.CropEdge.LEFT, 0.15));
        assertEquals(150, FramingMath.nudge(1000, 2000, top, CropCheckResponse.CropEdge.BOTTOM, 0.15).getImageVerticalOffset());

        ImageGenParams nearTop = FramingMath.frameAround(1000, 2000, 500, 560, null);
        assertEquals(0, FramingMath.nudge(1000, 2000, nearTop, CropCheckResponse.CropEdge.TOP, 0.15).getImageVerticalOffset());
    }

    @Test
    public void vision_llmFails_fallsBackToCenter() {
        llmClient.thenThrow(new LlmException("overloaded"));

        assertEquals(500, visionFramer.frame(image(2000, 1000), 1000).getImageHorizontalOffset());
    }

    @Test
    public void vision_llmDisabled_centersWithoutCall() {
        llmClient.enabled(false);

        assertEquals(500, visionFramer.frame(image(2000, 1000), 1000).getImageHorizontalOffset());
        assertTrue(llmClient.calls.isEmpty());
    }
}
