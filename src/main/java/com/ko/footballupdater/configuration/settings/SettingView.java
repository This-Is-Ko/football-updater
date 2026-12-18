package com.ko.footballupdater.configuration.settings;

/**
 * A setting as shown on the settings page. For a secret, value holds only "Set, N chars" or "Not set".
 */
public record SettingView(String group, String envKey, String propertyKey, String description, boolean secret,
                          String value, String source, Status status, String note) {

    public enum Status { OK, NOT_SET, WARNING }

    public boolean isBlank() {
        return value == null || value.isEmpty();
    }
}
