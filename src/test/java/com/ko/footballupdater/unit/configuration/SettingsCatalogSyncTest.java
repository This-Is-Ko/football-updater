package com.ko.footballupdater.unit.configuration;

import com.ko.footballupdater.configuration.settings.SettingDefinition;
import com.ko.footballupdater.configuration.settings.SettingsCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SettingsCatalogSyncTest {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([A-Z0-9_]+)");

    @Test
    public void catalogListsExactlyThePlaceholdersInApplicationProperties() throws Exception {
        String text;
        try (InputStream in = new ClassPathResource("application.properties").getInputStream()) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Set<String> placeholders = new TreeSet<>();
        for (String line : text.split("\\R")) {
            if (line.trim().startsWith("#")) {
                continue;
            }
            Matcher m = PLACEHOLDER.matcher(line);
            while (m.find()) {
                placeholders.add(m.group(1));
            }
        }
        Set<String> catalog = SettingsCatalog.SETTINGS.stream().map(SettingDefinition::envKey)
                .collect(Collectors.toCollection(TreeSet::new));

        assertEquals(placeholders, catalog, "SettingsCatalog must list every ${ENV_KEY} in application.properties");
    }

    @Test
    public void catalogPropertyKeysExistInApplicationProperties() throws Exception {
        Properties props = new Properties();
        try (InputStream in = new ClassPathResource("application.properties").getInputStream()) {
            props.load(in);
        }
        Set<String> envKeys = new HashSet<>();
        for (SettingDefinition definition : SettingsCatalog.SETTINGS) {
            assertTrue(envKeys.add(definition.envKey()), "Duplicate " + definition.envKey());
            if (definition.propertyKey() != null) {
                String raw = props.getProperty(definition.propertyKey());
                assertTrue(raw != null && raw.contains("${" + definition.envKey()),
                        definition.propertyKey() + " should use ${" + definition.envKey() + "}");
            }
        }
        for (SettingsCatalog.FixedSetting fixed : SettingsCatalog.FIXED) {
            assertTrue(props.containsKey(fixed.key()), "Fixed setting " + fixed.key() + " is not in application.properties");
        }
    }
}
