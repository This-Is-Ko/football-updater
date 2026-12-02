package com.ko.footballupdater.unit.llm;

import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.configuration.LlmProperties;
import com.ko.footballupdater.llm.VisionQaService;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.photo.CenterFramer;
import com.ko.footballupdater.photo.ImageFetcher;
import com.ko.footballupdater.photo.SubjectBoxResponse;
import com.ko.footballupdater.photo.VisionFramer;
import com.ko.footballupdater.photo.face.IdentityCrossCheck;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * LLM_VISION_ENABLED=false skips every vision request while text features keep working.
 */
public class VisionDisabledTest {

    private StubLlmClient llmClient;
    private LlmProperties llmProperties;

    @BeforeEach
    public void setup() {
        llmClient = new StubLlmClient();
        llmProperties = new LlmProperties();
        llmProperties.setVisionEnabled(false);
    }

    @Test
    public void visionFramer_fallsBackToCenterWithoutRequest() {
        llmClient.thenReturn(new SubjectBoxResponse(true, 0.7, 0.1, 0.9, 0.9));
        VisionFramer framer = new VisionFramer();
        ReflectionTestUtils.setField(framer, "llmClient", llmClient);
        ReflectionTestUtils.setField(framer, "llmProperties", llmProperties);
        ReflectionTestUtils.setField(framer, "centerFramer", new CenterFramer());

        assertEquals(500, framer.frame(new BufferedImage(2000, 1000, BufferedImage.TYPE_INT_RGB), 1000).getImageHorizontalOffset());
        assertTrue(llmClient.calls.isEmpty());
    }

    @Test
    public void visionQa_skippedWithoutRequest() {
        VisionQaService qa = new VisionQaService();
        ReflectionTestUtils.setField(qa, "llmClient", llmClient);
        ReflectionTestUtils.setField(qa, "llmProperties", llmProperties);
        ReflectionTestUtils.setField(qa, "imageGeneratorProperties", new ImageGeneratorProperties());
        ReflectionTestUtils.setField(qa, "imageFetcher", mock(ImageFetcher.class));
        Post post = LlmTestData.post(1, "Jamie Rivers");
        post.setImagesUrls(new ArrayList<>(List.of("https://s3/a.jpg")));

        qa.review(post);

        assertTrue(llmClient.calls.isEmpty());
        assertNull(post.getQaPassed());
    }

    @Test
    public void identityCrossCheck_unavailableWithoutRequest() {
        IdentityCrossCheck crossCheck = new IdentityCrossCheck();
        ReflectionTestUtils.setField(crossCheck, "llmClient", llmClient);
        ReflectionTestUtils.setField(crossCheck, "llmProperties", llmProperties);

        assertFalse(crossCheck.isAvailable());
        IdentityCrossCheck.Result result = crossCheck.check(LlmTestData.post(1, "Jamie Rivers").getPlayer(), null,
                new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));
        assertEquals(IdentityCrossCheck.Verdict.UNKNOWN, result.verdict());
        assertTrue(llmClient.calls.isEmpty());
    }
}
