package com.ko.footballupdater.configuration.settings;

/**
 * One configurable key shown on the settings page.
 *
 * @param group       card the key is listed under
 * @param envKey      name set in application-prod.properties or the environment, as used in the placeholder
 * @param propertyKey Spring property the placeholder feeds, or null when the env key only forms part of one
 *                    (the datasource URL parts), in which case the env key itself is read
 * @param defaultValue default from the placeholder, used only when propertyKey is null
 * @param description what the key is for
 * @param secret      when true the page shows only whether it is set and its length
 * @param required    whether a blank value is a problem
 * @param enabledBy   boolean property that turns the key's feature on, for {@link Requirement#WHEN_ENABLED}
 */
public record SettingDefinition(String group, String envKey, String propertyKey, String defaultValue,
                                String description, boolean secret, Requirement required, String enabledBy) {

    public enum Requirement { NO, YES, WHEN_ENABLED }
}
