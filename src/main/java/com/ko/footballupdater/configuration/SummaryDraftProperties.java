package com.ko.footballupdater.configuration;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configuration for building summary drafts automatically from the editor's summary groups.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "summary.auto")
public class SummaryDraftProperties {

    /**
     * When false, summary groups are only added to the reviewer notes, as before.
     */
    private boolean enabled = false;

    /**
     * Most player posts in one automatic summary. Extra posts are left out of it.
     */
    private int maxPosts = 12;
}
