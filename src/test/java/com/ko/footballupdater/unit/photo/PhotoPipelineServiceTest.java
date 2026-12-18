package com.ko.footballupdater.unit.photo;

import com.ko.footballupdater.configuration.FaceMatchingProperties;
import com.ko.footballupdater.configuration.PhotoProperties;
import com.ko.footballupdater.photo.face.FaceSidecarClient;
import com.ko.footballupdater.photo.face.IdentityCrossCheck;
import com.ko.footballupdater.repositories.PlayerFaceEmbeddingRepository;
import com.ko.footballupdater.models.Match;
import com.ko.footballupdater.models.Player;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.photo.CenterFramer;
import com.ko.footballupdater.photo.FaceMatcherSidecarClient;
import com.ko.footballupdater.photo.Framer;
import com.ko.footballupdater.photo.ImageFetchException;
import com.ko.footballupdater.photo.ImageFetcher;
import com.ko.footballupdater.photo.ManualUrlPhotoSource;
import com.ko.footballupdater.photo.NoOpPlayerMatcher;
import com.ko.footballupdater.photo.NoPhotoSource;
import com.ko.footballupdater.photo.PhotoCandidate;
import com.ko.footballupdater.photo.PhotoPipelineService;
import com.ko.footballupdater.photo.PhotoSource;
import com.ko.footballupdater.photo.PlayerMatcher;
import com.ko.footballupdater.photo.MatchResult;
import com.ko.footballupdater.unit.llm.LlmTestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.awt.image.BufferedImage;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PhotoPipelineServiceTest {

    /**
     * Stands in for a future automatic photo source.
     */
    static class FakeAutomaticSource implements PhotoSource {
        @Override
        public String name() {
            return "FAKE_AUTO";
        }

        @Override
        public List<PhotoCandidate> findCandidates(Player player, Match match) {
            return List.of(new PhotoCandidate("https://photos.example/auto.jpg", "FAKE_AUTO", "CC BY", null, null));
        }
    }

    private PhotoPipelineService service;
    private PhotoProperties photoProperties;
    private ImageFetcher imageFetcher;
    private Post post;

    @BeforeEach
    public void setup() throws Exception {
        service = new PhotoPipelineService();
        photoProperties = new PhotoProperties();
        imageFetcher = mock(ImageFetcher.class);
        when(imageFetcher.fetchImage(anyString())).thenReturn(new BufferedImage(2000, 1000, BufferedImage.TYPE_INT_RGB));
        ManualUrlPhotoSource manualSource = new ManualUrlPhotoSource();
        // Stands in for the VISION framer
        Framer visionFramer = new Framer() {
            @Override
            public String name() {
                return "VISION";
            }

            @Override
            public com.ko.footballupdater.models.form.ImageGenParams frame(BufferedImage image, int targetSize) {
                return new com.ko.footballupdater.models.form.ImageGenParams();
            }
        };
        ReflectionTestUtils.setField(service, "photoProperties", photoProperties);
        ReflectionTestUtils.setField(service, "photoSources", List.of(new NoPhotoSource(), manualSource, new FakeAutomaticSource()));
        FaceMatcherSidecarClient faceMatcher = new FaceMatcherSidecarClient();
        ReflectionTestUtils.setField(faceMatcher, "properties", new FaceMatchingProperties());
        ReflectionTestUtils.setField(faceMatcher, "embeddingRepository", mock(PlayerFaceEmbeddingRepository.class));
        ReflectionTestUtils.setField(faceMatcher, "sidecarClient", mock(FaceSidecarClient.class));
        ReflectionTestUtils.setField(faceMatcher, "identityCrossCheck", mock(IdentityCrossCheck.class));
        ReflectionTestUtils.setField(service, "playerMatchers", List.of(new NoOpPlayerMatcher(), faceMatcher));
        ReflectionTestUtils.setField(service, "framers", List.of(new CenterFramer(), visionFramer));
        ReflectionTestUtils.setField(service, "imageFetcher", imageFetcher);
        ReflectionTestUtils.setField(service, "manualUrlPhotoSource", manualSource);
        post = LlmTestData.post(1, "Jamie Rivers");
    }

    @Test
    public void defaults_noSourceNoopMatcherCenterFramer() {
        assertEquals(List.of(NoPhotoSource.NAME), service.activeSources().stream().map(PhotoSource::name).toList());
        assertEquals(NoOpPlayerMatcher.NAME, service.matcher().name());
        assertEquals(CenterFramer.NAME, service.framer().name());
        assertTrue(service.findAutomaticPhoto(post).isEmpty());
    }

    @Test
    public void config_priorityListAndNamesAreCaseInsensitive() {
        photoProperties.setSources(List.of(" manual_url", "UNKNOWN", "none"));
        photoProperties.setMatcher("face_sidecar");
        photoProperties.setFramer("vision");

        assertEquals(List.of(ManualUrlPhotoSource.NAME, NoPhotoSource.NAME), service.activeSources().stream().map(PhotoSource::name).toList());
        assertEquals(FaceMatcherSidecarClient.NAME, service.matcher().name());
        assertEquals("VISION", service.framer().name());
    }

    @Test
    public void config_unknownMatcherAndFramer_fallBackToSafeDefaults() {
        photoProperties.setMatcher("YOLO");
        photoProperties.setFramer("FANCY");

        assertEquals(NoOpPlayerMatcher.NAME, service.matcher().name());
        assertEquals(CenterFramer.NAME, service.framer().name());
    }

    @Test
    public void automaticPhoto_noopMatcher_neverUsed() throws Exception {
        photoProperties.setSources(List.of("FAKE_AUTO"));

        assertTrue(service.findAutomaticPhoto(post).isEmpty());
        // It was considered and rejected by the matcher
        verify(imageFetcher).fetchImage("https://photos.example/auto.jpg");
    }

    @Test
    public void automaticPhoto_faceSidecar_playerNotEnrolled_skipped() {
        photoProperties.setSources(List.of("FAKE_AUTO"));
        photoProperties.setMatcher(FaceMatcherSidecarClient.NAME);

        assertTrue(service.findAutomaticPhoto(post).isEmpty());
    }

    @Test
    public void manualPhoto_noopMatcher_passesAndIsFramed() throws Exception {
        PhotoPipelineService.SelectedPhoto photo = service.prepareManualPhoto(post, " https://photos.example/mine.jpg ", " Taken by me ");

        assertEquals("https://photos.example/mine.jpg", photo.candidate().url());
        assertEquals(ManualUrlPhotoSource.NAME, photo.candidate().sourceName());
        assertEquals("Taken by me", photo.candidate().licence());
        assertTrue(photo.matchResult().passed());
        assertEquals(500, photo.imageGenParams().getImageHorizontalOffset());
    }

    @Test
    public void manualPhoto_fetchFails_throws() throws Exception {
        when(imageFetcher.fetchImage(anyString())).thenThrow(new ImageFetchException("Image URL must use http or https"));

        assertThrows(ImageFetchException.class, () -> service.prepareManualPhoto(post, "file:///etc/passwd", null));
    }

    @Test
    public void manualPhoto_faceSidecar_unverified_passesWithZeroConfidence() throws Exception {
        photoProperties.setMatcher(FaceMatcherSidecarClient.NAME);

        PhotoPipelineService.SelectedPhoto photo = service.prepareManualPhoto(post, "https://photos.example/mine.jpg", null);
        assertTrue(photo.matchResult().passed());
        assertEquals(0, photo.matchResult().confidence());
    }

    @Test
    public void searchAutomaticPhoto_defaults_notesNoSourcesConfigured() throws Exception {
        PhotoPipelineService.AutomaticPhotoSearch search = service.searchAutomaticPhoto(post);

        assertTrue(search.photo().isEmpty());
        assertEquals(List.of("No automatic photo sources configured (PHOTO_SOURCES=NONE)"), search.notes());
        verify(imageFetcher, never()).fetchImage(anyString());
    }

    @Test
    public void searchAutomaticPhoto_unknownSource_noted() {
        photoProperties.setSources(List.of("INSTAGRAM_FEEDS"));

        PhotoPipelineService.AutomaticPhotoSearch search = service.searchAutomaticPhoto(post);

        assertTrue(search.notes().contains("Unknown photo sources in PHOTO_SOURCES: INSTAGRAM_FEEDS"));
        assertTrue(search.notes().contains("No automatic photo sources configured (PHOTO_SOURCES=INSTAGRAM_FEEDS)"));
    }

    @Test
    public void searchAutomaticPhoto_rejectedCandidates_notedWithReasons() {
        photoProperties.setSources(List.of("FAKE_AUTO"));

        PhotoPipelineService.AutomaticPhotoSearch search = service.searchAutomaticPhoto(post);

        assertTrue(search.photo().isEmpty());
        assertTrue(search.notes().contains("FAKE_AUTO: 1 candidate photos"), search.notes().toString());
        assertTrue(search.notes().stream().anyMatch(note -> note.startsWith("FAKE_AUTO photo 1 rejected by NOOP")), search.notes().toString());
    }

    @Test
    public void searchAutomaticPhoto_downloadFails_noted() throws Exception {
        photoProperties.setSources(List.of("FAKE_AUTO"));
        when(imageFetcher.fetchImage(anyString())).thenThrow(new ImageFetchException("Image download failed with status 403"));

        PhotoPipelineService.AutomaticPhotoSearch search = service.searchAutomaticPhoto(post);

        assertTrue(search.notes().contains("FAKE_AUTO photo 1 failed: Image download failed with status 403"), search.notes().toString());
    }

    @Test
    public void noPhotoSource_returnsNothing() throws Exception {
        assertTrue(new NoPhotoSource().findCandidates(post.getPlayer(), null).isEmpty());
        verify(imageFetcher, never()).fetchImage(anyString());
    }

    /**
     * Source with three candidates and a matcher that passes every photo, for the size preference.
     */
    private void useThreePassingCandidates() {
        PhotoSource threeSource = new PhotoSource() {
            @Override
            public String name() {
                return "THREE";
            }

            @Override
            public List<PhotoCandidate> findCandidates(Player player, Match match) {
                return List.of(new PhotoCandidate("https://photos.example/1.jpg", "THREE", null, null, null),
                        new PhotoCandidate("https://photos.example/2.jpg", "THREE", null, null, null),
                        new PhotoCandidate("https://photos.example/3.jpg", "THREE", null, null, null));
            }
        };
        PlayerMatcher passing = new PlayerMatcher() {
            @Override
            public String name() {
                return "PASS";
            }

            @Override
            public MatchResult match(Player player, PhotoCandidate candidate, BufferedImage image) {
                return MatchResult.pass(1, "test");
            }
        };
        ReflectionTestUtils.setField(service, "photoSources", List.of(threeSource));
        ReflectionTestUtils.setField(service, "playerMatchers", List.of(new NoOpPlayerMatcher(), passing));
        photoProperties.setSources(List.of("THREE"));
        photoProperties.setMatcher("PASS");
    }

    @Test
    public void searchAutomaticPhoto_smallPhoto_skippedForLargerOne() throws Exception {
        useThreePassingCandidates();
        when(imageFetcher.fetchImage("https://photos.example/1.jpg")).thenReturn(new BufferedImage(1080, 566, BufferedImage.TYPE_INT_RGB));
        when(imageFetcher.fetchImage("https://photos.example/2.jpg")).thenReturn(new BufferedImage(1080, 1350, BufferedImage.TYPE_INT_RGB));

        PhotoPipelineService.AutomaticPhotoSearch search = service.searchAutomaticPhoto(post);

        assertEquals("https://photos.example/2.jpg", search.photo().orElseThrow().candidate().url());
        assertTrue(search.notes().stream().anyMatch(note -> note.contains("photo 1 is small (1080x566)")), search.notes().toString());
        verify(imageFetcher, never()).fetchImage("https://photos.example/3.jpg");
    }

    @Test
    public void searchAutomaticPhoto_allSmall_usesLargestWithNote() throws Exception {
        useThreePassingCandidates();
        when(imageFetcher.fetchImage("https://photos.example/1.jpg")).thenReturn(new BufferedImage(1080, 566, BufferedImage.TYPE_INT_RGB));
        when(imageFetcher.fetchImage("https://photos.example/2.jpg")).thenReturn(new BufferedImage(640, 800, BufferedImage.TYPE_INT_RGB));
        when(imageFetcher.fetchImage("https://photos.example/3.jpg")).thenReturn(new BufferedImage(500, 500, BufferedImage.TYPE_INT_RGB));

        PhotoPipelineService.AutomaticPhotoSearch search = service.searchAutomaticPhoto(post);

        assertEquals("https://photos.example/2.jpg", search.photo().orElseThrow().candidate().url());
        assertTrue(search.notes().stream().anyMatch(note -> note.contains("using the largest match (640x800)")), search.notes().toString());
    }
}
