package com.ko.footballupdater.configuration.settings;

import com.ko.footballupdater.configuration.settings.SettingDefinition.Requirement;
import com.ko.footballupdater.configuration.settings.SettingView.Status;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the values the running app uses for the keys in {@link SettingsCatalog}. Secret values never leave this
 * class: a secret's view carries only whether it is set and its length.
 */
@Service
public class SettingsService {

    static final String DEFAULT_SOURCE = "Default";

    private static final Pattern RESOURCE_NAME = Pattern.compile("\\[([^\\]]+)]");

    /**
     * Built-in placeholder defaults in application.properties that mean the real value was never set.
     */
    private static final Map<String, String> PLACEHOLDER_DEFAULTS = Map.of(
            "AWS_ACCESS_KEY", "access key",
            "AWS_SECRET_KEY", "secret key",
            "SPRING_DATASOURCE_PASSWORD", "password");

    private final ConfigurableEnvironment environment;

    public SettingsService(ConfigurableEnvironment environment) {
        this.environment = environment;
    }

    public Map<String, List<SettingView>> getSettingsByGroup() {
        Map<String, List<SettingView>> groups = new LinkedHashMap<>();
        for (SettingView view : getSettings()) {
            groups.computeIfAbsent(view.group(), g -> new ArrayList<>()).add(view);
        }
        return groups;
    }

    public List<SettingView> getSettings() {
        List<SettingView> views = new ArrayList<>();
        for (SettingDefinition definition : SettingsCatalog.SETTINGS) {
            views.add(toView(definition));
        }
        return views;
    }

    public List<FixedView> getFixedSettings() {
        return SettingsCatalog.FIXED.stream()
                .map(f -> new FixedView(f.key(), f.description(), resolve(f.key())))
                .toList();
    }

    private SettingView toView(SettingDefinition definition) {
        String raw = rawValue(definition);
        boolean blank = raw == null || raw.isBlank();
        String value = definition.secret() ? (blank ? "Not set" : "Set, " + raw.length() + " chars") : (raw == null ? "" : raw);

        Status status = blank ? Status.NOT_SET : Status.OK;
        String note = null;

        if (blank && definition.required() == Requirement.YES) {
            status = Status.WARNING;
            note = "Required but not set";
        } else if (blank && definition.required() == Requirement.WHEN_ENABLED && isNeeded(definition)) {
            status = Status.WARNING;
            note = "Needed while " + definition.enabledBy() + " is on";
        } else if (!blank && raw.equals(PLACEHOLDER_DEFAULTS.get(definition.envKey()))) {
            status = Status.WARNING;
            note = "Still the built-in placeholder value";
        }

        String extra = extraWarning(definition.envKey(), raw, blank);
        if (extra != null) {
            status = Status.WARNING;
            note = note == null ? extra : note + ". " + extra;
        }
        if (note == null && blank && "DISCORD_WEBHOOK_URL".equals(definition.envKey())) {
            note = "Discord posts are off while this is blank";
        }

        return new SettingView(definition.group(), definition.envKey(), definition.propertyKey(),
                definition.description(), definition.secret(), value, source(definition), status, note);
    }

    private boolean isNeeded(SettingDefinition definition) {
        if (!isTrue(definition.enabledBy())) {
            return false;
        }
        // The base URL only matters for the OpenAI-compatible provider
        if ("LLM_BASE_URL".equals(definition.envKey())) {
            return "openai".equalsIgnoreCase(resolve("llm.provider"));
        }
        return true;
    }

    private String extraWarning(String envKey, String raw, boolean blank) {
        switch (envKey) {
            case "REVIEW_LINK_SECRET" -> {
                if (!blank && raw.length() < 32) {
                    return "Shorter than 32 characters, so review links stay off";
                }
                if (blank && isSet("review-link.baseUrl")) {
                    return "Review links stay off until REVIEW_LINK_SECRET is set too";
                }
            }
            case "REVIEW_LINK_BASE_URL" -> {
                if (blank && isSet("review-link.secret")) {
                    return "Review links stay off until REVIEW_LINK_BASE_URL is set too";
                }
            }
            case "PHOTO_FRAMER" -> {
                if ("VISION".equalsIgnoreCase(raw) && !(isTrue("llm.enabled") && isTrue("llm.visionEnabled"))) {
                    return "VISION framing needs llm.enabled and llm.visionEnabled on";
                }
            }
            default -> {
            }
        }
        return null;
    }

    private String rawValue(SettingDefinition definition) {
        if (definition.propertyKey() == null) {
            String value = resolve(definition.envKey());
            return value == null ? definition.defaultValue() : value;
        }
        return resolve(definition.propertyKey());
    }

    /**
     * Where the value came from: the first property source that sets the property itself, unless that is the
     * placeholder in application.properties, in which case the first source that sets the env key.
     */
    String source(SettingDefinition definition) {
        if (definition.propertyKey() != null) {
            for (PropertySource<?> propertySource : environment.getPropertySources()) {
                if (skip(propertySource) || !propertySource.containsProperty(definition.propertyKey())) {
                    continue;
                }
                Object raw = propertySource.getProperty(definition.propertyKey());
                if (raw != null && raw.toString().contains("${" + definition.envKey())) {
                    break;
                }
                return label(propertySource);
            }
        }
        for (PropertySource<?> propertySource : environment.getPropertySources()) {
            if (!skip(propertySource) && propertySource.containsProperty(definition.envKey())) {
                return label(propertySource);
            }
        }
        return DEFAULT_SOURCE;
    }

    private static boolean skip(PropertySource<?> propertySource) {
        // Spring Boot's attached view over all the other sources
        return "configurationProperties".equals(propertySource.getName());
    }

    static String label(PropertySource<?> propertySource) {
        String name = propertySource.getName();
        switch (name) {
            case "systemEnvironment":
                return "Environment variable";
            case "systemProperties":
                return "JVM system property";
            case "commandLineArgs":
                return "Command line";
            default:
                Matcher matcher = RESOURCE_NAME.matcher(name);
                if (matcher.find()) {
                    String path = matcher.group(1).replace('\\', '/');
                    return path.substring(path.lastIndexOf('/') + 1);
                }
                return name;
        }
    }

    private String resolve(String key) {
        try {
            return environment.getProperty(key);
        } catch (IllegalArgumentException ex) {
            // Placeholder with no default and nothing setting it
            return null;
        }
    }

    private boolean isSet(String key) {
        String value = resolve(key);
        return value != null && !value.isBlank();
    }

    private boolean isTrue(String key) {
        return key != null && Boolean.parseBoolean(resolve(key));
    }

    public record FixedView(String key, String description, String value) {
    }
}
