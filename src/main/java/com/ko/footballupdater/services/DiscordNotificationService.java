package com.ko.footballupdater.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ko.footballupdater.configuration.DiscordProperties;
import com.ko.footballupdater.models.DraftStatus;
import com.ko.footballupdater.models.Match;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.models.PlayerMatchPerformanceStats;
import com.ko.footballupdater.utils.DateTimeHelper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * Posts a message to a Discord webhook when an update run creates posts, with a signed review link per draft
 * so it can be approved from a phone. Failures are logged and never stop the update run.
 */
@Slf4j
@Service
public class DiscordNotificationService {

    // Discord allows at most 10 embeds per message
    public static final int MAX_EMBEDS_PER_MESSAGE = 10;
    private static final int MAX_TITLE = 256;
    private static final int MAX_CONTENT = 2000;
    private static final long MAX_RETRY_WAIT_MILLIS = 10_000;
    private static final int EMBED_COLOUR = 0x2ECC71;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private DiscordProperties discordProperties;

    @Autowired
    private ReviewLinkService reviewLinkService;

    private volatile HttpClient httpClient;

    private Sleeper sleeper = Thread::sleep;

    public boolean isActive() {
        return discordProperties.isActive();
    }

    /**
     * Sends the new posts to the webhook. Issues a review link for each pending draft, which sets a nonce on the
     * post that the caller saves.
     *
     * @return true when every message was accepted
     */
    public boolean sendNewPosts(List<Post> posts) {
        if (!isActive() || posts == null || posts.isEmpty()) {
            return false;
        }
        boolean allSent = true;
        for (int start = 0; start < posts.size(); start += MAX_EMBEDS_PER_MESSAGE) {
            List<Post> chunk = posts.subList(start, Math.min(start + MAX_EMBEDS_PER_MESSAGE, posts.size()));
            String payload = buildPayload(chunk, start == 0 ? posts.size() : -1);
            allSent &= send(payload);
        }
        if (allSent) {
            log.atInfo().setMessage("Sent Discord notification").addKeyValue("posts", posts.size()).log();
        }
        return allSent;
    }

    /**
     * @param total number of posts in the run, shown in the first message; negative for follow-up messages
     */
    public String buildPayload(List<Post> posts, int total) {
        ObjectNode root = MAPPER.createObjectNode();
        if (total >= 0) {
            StringBuilder content = new StringBuilder();
            content.append(total == 1 ? "1 new post is ready" : total + " new posts are ready");
            String queueUrl = reviewLinkService.reviewQueueUrl();
            if (queueUrl != null) {
                content.append(" - review queue: ").append(queueUrl);
            }
            root.put("content", truncate(content.toString(), MAX_CONTENT));
        }
        // Never ping anyone, whatever ends up in the text
        root.putObject("allowed_mentions").putArray("parse");

        ArrayNode embeds = root.putArray("embeds");
        boolean reviewLinksEnabled = reviewLinkService.isEnabled();
        for (Post post : posts) {
            ObjectNode embed = embeds.addObject();
            embed.put("title", truncate(title(post), MAX_TITLE));
            embed.put("color", EMBED_COLOUR);

            String reviewLink = reviewLinksEnabled && isPendingReview(post) ? reviewLinkService.issueLink(post) : null;
            if (reviewLink != null) {
                embed.put("url", reviewLink);
                embed.put("description", "[Review this draft](" + reviewLink + ")");
            } else if (post.getDraftStatus() != null) {
                embed.put("description", "Status: " + post.getDraftStatus());
            }

            ArrayNode fields = embed.putArray("fields");
            String matchLine = matchLine(post);
            if (matchLine != null) {
                addField(fields, "Match", matchLine);
            }
            PlayerMatchPerformanceStats stats = post.getPlayerMatchPerformanceStats();
            if (stats != null && stats.getDataSourceSiteName() != null) {
                addField(fields, "Source", stats.getDataSourceSiteName().toString());
            }

            List<String> images = post.getImagesUrls();
            if (!images.isEmpty() && images.get(0) != null && images.get(0).startsWith("http")) {
                embed.putObject("thumbnail").put("url", images.get(0));
            }
        }
        try {
            return MAPPER.writeValueAsString(root);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to encode Discord payload", ex);
        }
    }

    private boolean send(String payload) {
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpRequest request;
            try {
                request = HttpRequest.newBuilder(URI.create(discordProperties.getWebhookUrl().trim()))
                        .timeout(Duration.ofMillis(discordProperties.getTimeoutMillis()))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                        .build();
            } catch (IllegalArgumentException ex) {
                // Don't log the URL, it is a credential
                log.atWarn().setMessage("Discord webhook URL is invalid").log();
                return false;
            }
            HttpResponse<String> response;
            try {
                response = client().send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (IOException ex) {
                log.atWarn().setMessage("Discord webhook unreachable: " + ex.getClass().getSimpleName()).log();
                return false;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return true;
            }
            if (status == 429 && attempt == 0) {
                long waitMillis = retryAfterMillis(response.body());
                log.atInfo().setMessage("Discord rate limited, retrying").addKeyValue("waitMillis", waitMillis).log();
                try {
                    sleeper.sleep(waitMillis);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                continue;
            }
            String body = response.body() == null ? "" : response.body();
            log.atWarn().setMessage("Discord webhook returned HTTP " + status + ": "
                    + body.substring(0, Math.min(body.length(), 300))).log();
            return false;
        }
        return false;
    }

    private static long retryAfterMillis(String body) {
        try {
            JsonNode retryAfter = MAPPER.readTree(body).get("retry_after");
            if (retryAfter != null && retryAfter.isNumber()) {
                long millis = (long) Math.ceil(retryAfter.asDouble() * 1000);
                return Math.max(0, Math.min(millis, MAX_RETRY_WAIT_MILLIS));
            }
        } catch (Exception ignored) {
            // Fall through to the default
        }
        return 1_000;
    }

    private static String title(Post post) {
        if (post.getPlayer() == null && SummaryDraftService.isSummary(post)) {
            return "Summary post";
        }
        return post.getPlayer() != null && post.getPlayer().getName() != null ? post.getPlayer().getName() : "Unknown player";
    }

    private static String matchLine(Post post) {
        PlayerMatchPerformanceStats stats = post.getPlayerMatchPerformanceStats();
        Match match = stats != null ? stats.getMatch() : null;
        if (match == null) {
            return null;
        }
        StringBuilder line = new StringBuilder();
        if (match.getHomeTeamName() != null && match.getAwayTeamName() != null) {
            line.append(match.getHomeTeamName());
            if (match.getHomeTeamScore() != null && match.getAwayTeamScore() != null) {
                line.append(' ').append(match.getHomeTeamScore()).append('-').append(match.getAwayTeamScore()).append(' ');
            } else {
                line.append(" vs ");
            }
            line.append(match.getAwayTeamName());
        }
        if (match.getDate() != null) {
            if (!line.isEmpty()) {
                line.append(", ");
            }
            line.append(DateTimeHelper.getDateAsFormattedString(match.getDate()));
        }
        return line.isEmpty() ? null : truncate(line.toString(), 1024);
    }

    private static void addField(ArrayNode fields, String name, String value) {
        ObjectNode field = fields.addObject();
        field.put("name", name);
        field.put("value", truncate(value, 1024));
        field.put("inline", true);
    }

    private static boolean isPendingReview(Post post) {
        return DraftStatus.PENDING_REVIEW.equals(post.getDraftStatus()) && !post.isPostedStatus();
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }

    private HttpClient client() {
        if (httpClient == null) {
            synchronized (this) {
                if (httpClient == null) {
                    httpClient = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofMillis(discordProperties.getTimeoutMillis()))
                            .followRedirects(HttpClient.Redirect.NEVER)
                            .build();
                }
            }
        }
        return httpClient;
    }

    public void setSleeper(Sleeper sleeper) {
        this.sleeper = sleeper;
    }

    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }
}
