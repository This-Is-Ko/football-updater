package com.ko.footballupdater.configuration;

import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "ig.post")
public class InstagramPostProperies {

    @NotNull
    private int version;

    private String accountName;

    private String defaultHashtags;

    /**
     * Pronouns for players without their own, used in generated captions. This account covers women's football.
     */
    private String defaultPronouns = "she/her";

}
