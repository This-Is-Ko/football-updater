package com.ko.footballupdater.configuration.settings;

import com.ko.footballupdater.configuration.settings.SettingDefinition.Requirement;

import java.util.ArrayList;
import java.util.List;

/**
 * Every ${ENV_KEY} placeholder in application.properties, with what it is for. SettingsCatalogSyncTest fails
 * when a placeholder is added or removed without updating this list.
 */
public final class SettingsCatalog {

    /**
     * Hardcoded properties worth seeing when debugging. They change only with a code change.
     */
    public static final List<FixedSetting> FIXED = List.of(
            new FixedSetting("llm.enabled", "LLM editor and caption agents on; off uses rule-based highlights and template captions"),
            new FixedSetting("llm.provider", "LLM API: anthropic, or openai for an OpenAI-compatible server"),
            new FixedSetting("llm.visionEnabled", "Vision features (framing, vision QA, identity cross-check) on"),
            new FixedSetting("llm.timeoutSeconds", "LLM request timeout"),
            new FixedSetting("llm.maxPostsPerRun", "Posts sent to the LLM agents per run"),
            new FixedSetting("aws.s3.enabled", "Upload generated images to S3"),
            new FixedSetting("aws.s3.bucketName", "S3 bucket for generated images"),
            new FixedSetting("image.generator.inputPath", "Folder the image generator reads base images from"),
            new FixedSetting("image.generator.outputPath", "Folder generated images are written to"),
            new FixedSetting("photo.face.sidecarUrl", "Face matcher sidecar URL"),
            new FixedSetting("fetch.proxyHosts", "Hosts fetched through the web-fetcher"),
            new FixedSetting("review-link.expiryHours", "Hours a phone review link stays valid"),
            new FixedSetting("summary.auto.maxPosts", "Most posts in an automatic summary draft"),
            new FixedSetting("photo.rescan.maxHours", "How long a pending draft is searched again for photos"),
            new FixedSetting("scheduler.tokenRefresh.cron", "When the Facebook token refresh check runs"));

    /**
     * Keys set on the Docker stack (stack.env and docker-compose.yml) that the app can't read.
     */
    public static final List<FixedSetting> STACK = List.of(
            new FixedSetting("CONFIG_DIR", "Host folder holding application-prod.properties, mounted read-only at /config"),
            new FixedSetting("HOST_DIR", "Host folder for app data, output images and tunnel config"),
            new FixedSetting("DB_PASSWORD", "MySQL password of the fu_app user, passed to the app as SPRING_DATASOURCE_PASSWORD"),
            new FixedSetting("DB_ROOT_PASSWORD", "MySQL root password"),
            new FixedSetting("TUNNEL_TOKEN", "Cloudflare tunnel token"),
            new FixedSetting("COMPOSE_PROFILES", "Set to tunnel to run the Cloudflare tunnel"),
            new FixedSetting("FACE_MIN_DET_SCORE", "Face sidecar: lowest face detection score kept"),
            new FixedSetting("FETCH_IMPERSONATE", "Web-fetcher: browser TLS fingerprint to imitate"),
            new FixedSetting("ALLOWED_HOSTS", "Web-fetcher: hosts it will fetch"));

    public static final List<SettingDefinition> SETTINGS;

    static {
        List<SettingDefinition> s = new ArrayList<>();
        String g;

        g = "Server";
        s.add(plain(g, "SERVER_FORWARD_HEADERS_STRATEGY", "server.forward-headers-strategy",
                "Trust X-Forwarded-* headers from the tunnel so redirects use the public https URL"));

        g = "Database";
        s.add(part(g, "SPRING_DATASOURCE_HOST", "localhost", "MySQL host"));
        s.add(part(g, "SPRING_DATASOURCE_PORT", "3306", "MySQL port"));
        s.add(part(g, "SPRING_DATASOURCE_NAME", "db_football_updater", "MySQL schema name"));
        s.add(plain(g, "SPRING_DATASOURCE_USERNAME", "spring.datasource.username", "MySQL user"));
        s.add(secret(g, "SPRING_DATASOURCE_PASSWORD", "spring.datasource.password", "MySQL password", Requirement.YES, null));

        g = "Security";
        s.add(secret(g, "ENDPOINT_SECRET", "endpoint.secret", "Auth-Secret header value required on /api/** calls", Requirement.YES, null));
        s.add(secret(g, "DASHBOARD_PASSWORD", "dashboard.password", "Password of the admin dashboard login", Requirement.YES, null));

        g = "Data";
        s.add(required(g, "DATASOURCE_PRIORITY", "datasource.priority", "Order stat sources are tried, e.g. SOFASCORE,FOTMOB,FBREF"));
        s.add(plain(g, "TEAM_NAME_SUFFIXES_TO_REMOVE", "team.nameSuffixesToRemove", "Suffixes removed from team names, e.g. FC"));
        s.add(plain(g, "FETCH_PROXY_URL", "fetch.proxyUrl", "Web-fetcher URL for the proxy hosts (Sofascore). Blank fetches everything directly"));

        g = "Posts";
        s.add(plain(g, "IG_POST_VERSION", "ig.post.version", "Instagram post layout version"));
        s.add(plain(g, "IG_POST_ACCOUNT_NAME", "ig.post.accountName", "Account name used in captions and images"));
        s.add(plain(g, "IG_POST_DEFAULT_HASHTAGS", "ig.post.defaultHashtags", "Hashtags added to every caption"));
        s.add(plain(g, "IMAGE_GENERATOR_EXTERNAL_IMAGE_STORE_URI", "image.generator.externalImageStoreUri", "Public base URL of uploaded images"));

        g = "S3";
        s.add(secret(g, "AWS_ACCESS_KEY", "aws.s3.accessKey", "Access key for uploading images to S3", Requirement.YES, null));
        s.add(secret(g, "AWS_SECRET_KEY", "aws.s3.secretKey", "Secret key for uploading images to S3", Requirement.YES, null));
        s.add(plain(g, "AWS_S3_OBJECT_KEY_PREFIX", "aws.s3.objectKeyPrefix", "Folder prefix for uploaded objects"));
        s.add(plain(g, "AWS_S3_ENVIRONMENT", "aws.s3.environment", "Environment folder in the bucket"));

        g = "Email";
        s.add(plain(g, "MAILER_IS_ENABLED", "mailer.enabled", "Send the update email after a run"));
        s.add(plain(g, "MAILER_SUBJECT", "mailer.subject", "Update email subject"));
        s.add(plain(g, "MAILER_FROM_NAME", "mailer.from.name", "Sender name"));
        s.add(whenOn(g, "MAILER_FROM_ADDRESS", "mailer.from.address", "Sender address", false, "mailer.enabled"));
        s.add(whenOn(g, "MAILER_FROM_PASSWORD", "mailer.from.password", "Sender SMTP or app password", true, "mailer.enabled"));
        s.add(plain(g, "MAILER_TO_NAME", "mailer.to.name", "Recipient name"));
        s.add(whenOn(g, "MAILER_TO_ADDRESS", "mailer.to.address", "Recipient address", false, "mailer.enabled"));
        s.add(plain(g, "MAILER_IS_ATTACH_IMAGES", "mailer.attachImages", "Attach generated images to the email"));

        g = "Discord";
        s.add(plain(g, "DISCORD_IS_ENABLED", "discord.enabled", "Post new drafts to Discord"));
        s.add(secret(g, "DISCORD_WEBHOOK_URL", "discord.webhookUrl", "Discord webhook URL. Discord stays off while blank", Requirement.NO, null));

        g = "Review links";
        s.add(plain(g, "REVIEW_LINK_BASE_URL", "review-link.baseUrl", "Public URL used in phone review links. Links are off unless this and the secret are set"));
        s.add(secret(g, "REVIEW_LINK_SECRET", "review-link.secret", "Signs phone review links, 32+ characters", Requirement.NO, null));

        g = "Facebook";
        s.add(plain(g, "FACEBOOK_API_CLIENT_ID", "facebook.api.clientId", "Meta app id"));
        s.add(secret(g, "FACEBOOK_API_CLIENT_SECRET", "facebook.api.clientSecret", "Meta app secret", Requirement.NO, null));
        s.add(plain(g, "FACEBOOK_API_REDIRECT_URI", "facebook.api.redirectUri", "OAuth callback URL, ending /facebook/auth"));
        s.add(plain(g, "FACEBOOK_API_INSTAGRAM_USER_ID", "facebook.api.instagram.userId", "Instagram business account posts are published to"));

        g = "TikTok";
        s.add(plain(g, "TIKTOK_API_CLIENT_KEY", "tiktok.api.clientKey", "TikTok app key"));
        s.add(secret(g, "TIKTOK_API_CLIENT_SECRET", "tiktok.api.clientSecret", "TikTok app secret", Requirement.NO, null));
        s.add(plain(g, "TIKTOK_API_REDIRECT_URI", "tiktok.api.redirectUri", "OAuth callback URL, ending /tiktok/auth"));

        g = "LLM";
        s.add(whenOn(g, "LLM_BASE_URL", "llm.baseUrl", "OpenAI-compatible server URL including /v1", false, "llm.enabled"));
        s.add(secret(g, "LLM_API_KEY", "llm.openaiApiKey", "Bearer token for that server, usually blank for a local one", Requirement.NO, null));
        s.add(plain(g, "LLM_MODEL", "llm.model", "Text model for the editor and caption agents"));
        s.add(plain(g, "LLM_VISION_MODEL", "llm.visionModel", "Model for photo framing and vision QA"));
        s.add(plain(g, "SUMMARY_AUTO_ENABLED", "summary.auto.enabled", "Build summary drafts for the review queue automatically"));

        g = "Photos";
        s.add(plain(g, "PHOTO_SOURCES", "photo.sources", "Photo sources in priority order, e.g. INSTAGRAM_FEED,MANUAL_URL. NONE for no photos"));
        s.add(plain(g, "PHOTO_MATCHER", "photo.matcher", "Checks a photo shows the player: NOOP or FACE_SIDECAR"));
        s.add(plain(g, "PHOTO_FRAMER", "photo.framer", "Crops the photo: CENTER or VISION"));
        s.add(plain(g, "PHOTO_INSTAGRAM_HASHTAGS", "photo.instagram.hashtags", "Hashtags the Instagram feed source searches for fan photos"));
        s.add(plain(g, "FACE_MIN_SIMILARITY", "photo.face.minSimilarity", "Face similarity below which the photo is not the player"));
        s.add(plain(g, "FACE_CONFIDENT_SIMILARITY", "photo.face.confidentSimilarity", "Face similarity at or above which the match is confident"));

        g = "Scheduler";
        s.add(plain(g, "SCHEDULER_ZONE", "scheduler.zone", "Time zone for the scheduled jobs"));
        s.add(plain(g, "SCHEDULER_PLAYER_UPDATE_CRON", "scheduler.playerUpdate.cron", "When the player update runs (Spring cron). - turns it off"));
        s.add(plain(g, "SCHEDULER_PHOTO_RESCAN_CRON", "scheduler.photoRescan.cron", "When pending drafts are searched again for photos (Spring cron). - turns it off"));

        SETTINGS = List.copyOf(s);
    }

    private SettingsCatalog() {
    }

    private static SettingDefinition plain(String group, String envKey, String propertyKey, String description) {
        return new SettingDefinition(group, envKey, propertyKey, null, description, false, Requirement.NO, null);
    }

    private static SettingDefinition required(String group, String envKey, String propertyKey, String description) {
        return new SettingDefinition(group, envKey, propertyKey, null, description, false, Requirement.YES, null);
    }

    private static SettingDefinition secret(String group, String envKey, String propertyKey, String description,
                                            Requirement required, String enabledBy) {
        return new SettingDefinition(group, envKey, propertyKey, null, description, true, required, enabledBy);
    }

    private static SettingDefinition whenOn(String group, String envKey, String propertyKey, String description,
                                            boolean secret, String enabledBy) {
        return new SettingDefinition(group, envKey, propertyKey, null, description, secret, Requirement.WHEN_ENABLED, enabledBy);
    }

    private static SettingDefinition part(String group, String envKey, String defaultValue, String description) {
        return new SettingDefinition(group, envKey, null, defaultValue, description, false, Requirement.NO, null);
    }

    public record FixedSetting(String key, String description) {
    }
}
