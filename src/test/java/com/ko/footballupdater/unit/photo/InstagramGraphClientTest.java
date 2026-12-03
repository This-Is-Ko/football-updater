package com.ko.footballupdater.unit.photo;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ko.footballupdater.photo.InstagramGraphClient;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class InstagramGraphClientTest {

    @SuppressWarnings("unchecked")
    private static List<InstagramGraphClient.IgPost> parse(String json) throws Exception {
        return (List<InstagramGraphClient.IgPost>) ReflectionTestUtils.invokeMethod(InstagramGraphClient.class, "parsePosts",
                new ObjectMapper().readTree(json));
    }

    @Test
    public void parsePosts_carouselKeepsImageSlideIndexes_skipsVideosAndReels() throws Exception {
        String json = """
                [
                  {"id": "1", "caption": "Full time", "media_type": "CAROUSEL_ALBUM", "permalink": "https://www.instagram.com/p/1/",
                   "timestamp": "2026-11-29T09:12:33+0000",
                   "children": {"data": [
                     {"id": "c0", "media_type": "IMAGE", "media_url": "https://cdn/c0.jpg"},
                     {"id": "c1", "media_type": "VIDEO", "media_url": "https://cdn/c1.mp4"},
                     {"id": "c2", "media_type": "IMAGE", "media_url": "https://cdn/c2.jpg"}
                   ]}},
                  {"id": "2", "media_type": "VIDEO", "media_url": "https://cdn/v.mp4", "timestamp": "2026-11-29T10:00:00+0000"},
                  {"id": "3", "media_type": "IMAGE", "timestamp": "2026-11-29T10:00:00+0000"}
                ]
                """;

        List<InstagramGraphClient.IgPost> posts = parse(json);

        assertEquals(1, posts.size());
        InstagramGraphClient.IgPost post = posts.get(0);
        assertEquals(List.of(new InstagramGraphClient.IgImage("https://cdn/c0.jpg", 0), new InstagramGraphClient.IgImage("https://cdn/c2.jpg", 2)), post.images());
        assertEquals(Instant.parse("2026-11-29T09:12:33Z"), post.timestamp().toInstant());
        assertEquals("https://www.instagram.com/p/1/", post.permalink());
    }
}
