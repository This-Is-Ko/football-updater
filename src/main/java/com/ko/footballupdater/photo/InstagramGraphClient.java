package com.ko.footballupdater.photo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ko.footballupdater.configuration.PhotoProperties;
import com.ko.footballupdater.services.FacebookApiService;
import com.ko.footballupdater.utils.UpdateRunCache;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads public posts from Instagram with the app's own Instagram login: other professional accounts through
 * Business Discovery, and hashtags through hashtag search. The token needs instagram_basic,
 * instagram_manage_insights and pages_read_engagement, and hashtag search also needs the Instagram Public Content
 * Access feature.
 */
@Slf4j
@Component
public class InstagramGraphClient {

    static final String GRAPH_BASE_URL = "https://graph.facebook.com/v18.0";
    private static final String MEDIA_FIELDS = "id,caption,media_type,media_url,permalink,timestamp,children{id,media_type,media_url}";
    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ", Locale.ROOT);

    /**
     * One image in a post. Index 0 is the cover photo.
     */
    public record IgImage(String mediaUrl, int index) {
    }

    /**
     * A post with its images, videos left out.
     */
    public record IgPost(String id, String caption, String permalink, Date timestamp, List<IgImage> images) {
    }

    @Autowired
    private FacebookApiService facebookApiService;

    @Autowired
    private PhotoProperties photoProperties;

    @Autowired
    private UpdateRunCache runCache;

    // A field so tests can point it at a local server
    private String graphBaseUrl = GRAPH_BASE_URL;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    // Hashtag ids never change, and each lookup counts against the 30 hashtags per 7 days limit
    private final Map<String, String> hashtagIds = new ConcurrentHashMap<>();

    /**
     * Recent posts of another Instagram professional account. In a player update run each account is read once,
     * however many players from the match need a photo, and an account that fails isn't retried in that run.
     */
    public List<IgPost> accountPosts(String username, int limit) throws Exception {
        String key = "ig-account:" + username.trim().toLowerCase(Locale.ROOT) + ":" + limit;
        return runCache.getCachingFailures(key, () -> List.copyOf(loadAccountPosts(username, limit)));
    }

    private List<IgPost> loadAccountPosts(String username, int limit) throws Exception {
        String fields = "business_discovery.username(" + username + "){media.limit(" + limit + "){" + MEDIA_FIELDS + "}}";
        JsonNode root = get("/" + userId(), Map.of("fields", fields));
        return parsePosts(root.path("business_discovery").path("media").path("data"));
    }

    /**
     * Posts from the last 24 hours with a hashtag. Instagram doesn't return the owner's username.
     * Read once per player update run, like {@link #accountPosts}.
     */
    public List<IgPost> hashtagPosts(String hashtag, int limit) throws Exception {
        String tag = hashtag.trim().replace("#", "").toLowerCase(Locale.ROOT);
        return runCache.getCachingFailures("ig-hashtag:" + tag + ":" + limit, () -> List.copyOf(loadHashtagPosts(tag, limit)));
    }

    private List<IgPost> loadHashtagPosts(String tag, int limit) throws Exception {
        String hashtagId = hashtagIds.get(tag);
        if (hashtagId == null) {
            JsonNode search = get("/ig_hashtag_search", Map.of("user_id", userId(), "q", tag));
            hashtagId = search.path("data").path(0).path("id").asText(null);
            if (hashtagId == null) {
                return List.of();
            }
            hashtagIds.put(tag, hashtagId);
        }
        JsonNode root = get("/" + hashtagId + "/recent_media",
                Map.of("user_id", userId(), "fields", MEDIA_FIELDS, "limit", String.valueOf(Math.min(limit, 50))));
        return parsePosts(root.path("data"));
    }

    private String userId() throws Exception {
        String userId = facebookApiService.instagramUserId();
        if (userId == null || userId.isBlank()) {
            throw new Exception("FACEBOOK_API_INSTAGRAM_USER_ID is not set");
        }
        return userId;
    }

    private JsonNode get(String path, Map<String, String> params) throws Exception {
        String token = facebookApiService.currentAccessToken();
        if (token == null) {
            throw new Exception("Not logged in to Instagram");
        }
        StringBuilder url = new StringBuilder(graphBaseUrl).append(path).append('?');
        for (Map.Entry<String, String> param : params.entrySet()) {
            url.append(encode(param.getKey())).append('=').append(encode(param.getValue())).append('&');
        }
        url.append("access_token=").append(encode(token));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url.toString()))
                .timeout(Duration.ofSeconds(photoProperties.getInstagram().getTimeoutSeconds()))
                .GET().build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode body = objectMapper.readTree(response.body() == null || response.body().isBlank() ? "{}" : response.body());
        if (response.statusCode() >= 400 || body.has("error")) {
            // Never log the URL, it holds the access token
            String message = body.path("error").path("message").asText("HTTP " + response.statusCode());
            throw new Exception("Instagram API error on " + path + ": " + message);
        }
        return body;
    }

    static List<IgPost> parsePosts(JsonNode data) {
        List<IgPost> posts = new ArrayList<>();
        if (data == null || !data.isArray()) {
            return posts;
        }
        for (JsonNode node : data) {
            List<IgImage> images = new ArrayList<>();
            String type = node.path("media_type").asText("");
            if ("CAROUSEL_ALBUM".equals(type)) {
                int index = 0;
                for (JsonNode child : node.path("children").path("data")) {
                    String url = child.path("media_url").asText(null);
                    if ("IMAGE".equals(child.path("media_type").asText("")) && url != null && !url.isBlank()) {
                        images.add(new IgImage(url, index));
                    }
                    index++;
                }
            } else if ("IMAGE".equals(type)) {
                String url = node.path("media_url").asText(null);
                if (url != null && !url.isBlank()) {
                    images.add(new IgImage(url, 0));
                }
            }
            if (images.isEmpty()) {
                continue;
            }
            posts.add(new IgPost(node.path("id").asText(), node.path("caption").asText(null),
                    node.path("permalink").asText(null), parseTimestamp(node.path("timestamp").asText(null)), images));
        }
        return posts;
    }

    static Date parseTimestamp(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Date.from(OffsetDateTime.parse(value, TIMESTAMP_FORMAT).toInstant());
        } catch (Exception ex) {
            try {
                return Date.from(OffsetDateTime.parse(value).toInstant());
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
