package com.ko.footballupdater.configuration;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Discord webhook that is told when an update run produces new posts.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "discord")
public class DiscordProperties {

    private boolean enabled = true;

    /**
     * Channel webhook URL. Anyone holding it can post to the channel, so keep it out of the repo and logs.
     * Notifications are off while this is blank.
     */
    private String webhookUrl;

    private long timeoutMillis = 10_000;

    public boolean isActive() {
        return enabled && webhookUrl != null && !webhookUrl.isBlank();
    }
}
