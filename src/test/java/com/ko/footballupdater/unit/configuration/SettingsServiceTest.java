package com.ko.footballupdater.unit.configuration;

import com.ko.footballupdater.configuration.settings.SettingView;
import com.ko.footballupdater.configuration.settings.SettingView.Status;
import com.ko.footballupdater.configuration.settings.SettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SettingsServiceTest {

    private static final String SECRET = "super-secret-dashboard-password";

    private MockEnvironment environment;
    private Map<String, Object> systemEnv;
    private Map<String, Object> prodFile;
    private Map<String, Object> defaults;

    @BeforeEach
    public void setup() {
        environment = new MockEnvironment();
        systemEnv = new HashMap<>();
        prodFile = new HashMap<>();
        defaults = new HashMap<>();
        // Same precedence as the app: environment, then the /config file, then the bundled application.properties
        environment.getPropertySources().addLast(new SystemEnvironmentPropertySource("systemEnvironment", systemEnv));
        environment.getPropertySources().addLast(new MapPropertySource(
                "Config resource 'file [/config/application-prod.properties]' via location 'file:/config/'", prodFile));
        environment.getPropertySources().addLast(new MapPropertySource(
                "Config resource 'class path resource [application.properties]' via location 'optional:classpath:/'", defaults));

        defaults.put("dashboard.password", "${DASHBOARD_PASSWORD}");
        defaults.put("ig.post.accountName", "${IG_POST_ACCOUNT_NAME:Instagram}");
        defaults.put("aws.s3.accessKey", "${AWS_ACCESS_KEY:access key}");
        defaults.put("review-link.baseUrl", "${REVIEW_LINK_BASE_URL:}");
        defaults.put("review-link.secret", "${REVIEW_LINK_SECRET:}");
        defaults.put("mailer.enabled", "${MAILER_IS_ENABLED:true}");
        defaults.put("mailer.from.address", "${MAILER_FROM_ADDRESS}");
        defaults.put("llm.enabled", "true");
        defaults.put("llm.visionEnabled", "false");
        defaults.put("llm.provider", "openai");
        defaults.put("llm.baseUrl", "${LLM_BASE_URL:}");
        defaults.put("photo.framer", "${PHOTO_FRAMER:CENTER}");
    }

    private SettingView view(String envKey) {
        return new SettingsService(environment).getSettings().stream()
                .filter(v -> v.envKey().equals(envKey)).findFirst().orElseThrow();
    }

    @Test
    public void secret_showsOnlySetAndLength() {
        prodFile.put("DASHBOARD_PASSWORD", SECRET);

        SettingView view = view("DASHBOARD_PASSWORD");

        assertEquals("Set, " + SECRET.length() + " chars", view.value());
        assertEquals(Status.OK, view.status());
        assertEquals("application-prod.properties", view.source());
        List<SettingView> all = new SettingsService(environment).getSettings();
        assertTrue(all.stream().noneMatch(v -> SECRET.equals(v.value()) || (v.note() != null && v.note().contains(SECRET))));
    }

    @Test
    public void requiredSecret_notSet_warns() {
        SettingView view = view("DASHBOARD_PASSWORD");

        assertEquals("Not set", view.value());
        assertEquals(Status.WARNING, view.status());
        assertEquals("Required but not set", view.note());
        assertEquals("Default", view.source());
    }

    @Test
    public void source_environmentVariableWinsOverFile() {
        prodFile.put("IG_POST_ACCOUNT_NAME", "from file");
        systemEnv.put("IG_POST_ACCOUNT_NAME", "from env");

        SettingView view = view("IG_POST_ACCOUNT_NAME");

        assertEquals("from env", view.value());
        assertEquals("Environment variable", view.source());
    }

    @Test
    public void source_defaultWhenNothingSetsIt() {
        SettingView view = view("IG_POST_ACCOUNT_NAME");

        assertEquals("Instagram", view.value());
        assertEquals("Default", view.source());
        assertEquals(Status.OK, view.status());
    }

    @Test
    public void source_propertySetDirectlyInAProfileFile() {
        environment.getPropertySources().addFirst(new MapPropertySource(
                "Config resource 'class path resource [application-local.properties]'", Map.of("ig.post.accountName", "local")));

        SettingView view = view("IG_POST_ACCOUNT_NAME");

        assertEquals("local", view.value());
        assertEquals("application-local.properties", view.source());
    }

    @Test
    public void placeholderDefault_warnsWithoutShowingIt() {
        SettingView view = view("AWS_ACCESS_KEY");

        assertEquals(Status.WARNING, view.status());
        assertEquals("Still the built-in placeholder value", view.note());
        assertFalse(view.value().contains("access key"));
    }

    @Test
    public void reviewLinkSecret_tooShort_warns() {
        prodFile.put("REVIEW_LINK_BASE_URL", "https://updater.example.com");
        prodFile.put("REVIEW_LINK_SECRET", "short");

        assertEquals(Status.WARNING, view("REVIEW_LINK_SECRET").status());
        assertEquals(Status.OK, view("REVIEW_LINK_BASE_URL").status());
    }

    @Test
    public void reviewLink_onlyOneSet_warnsOnTheBlankOne() {
        prodFile.put("REVIEW_LINK_SECRET", "x".repeat(40));

        SettingView baseUrl = view("REVIEW_LINK_BASE_URL");

        assertEquals(Status.WARNING, baseUrl.status());
        assertEquals(Status.OK, view("REVIEW_LINK_SECRET").status());
    }

    @Test
    public void reviewLink_neitherSet_isJustNotSet() {
        assertEquals(Status.NOT_SET, view("REVIEW_LINK_BASE_URL").status());
        assertEquals(Status.NOT_SET, view("REVIEW_LINK_SECRET").status());
    }

    @Test
    public void whenEnabled_warnsOnlyWhileFeatureIsOn() {
        assertEquals(Status.WARNING, view("MAILER_FROM_ADDRESS").status());

        prodFile.put("MAILER_IS_ENABLED", "false");

        SettingView view = view("MAILER_FROM_ADDRESS");
        assertEquals(Status.NOT_SET, view.status());
        assertNull(view.note());
    }

    @Test
    public void llmBaseUrl_neededForOpenAiProviderOnly() {
        assertEquals(Status.WARNING, view("LLM_BASE_URL").status());

        defaults.put("llm.provider", "anthropic");

        assertEquals(Status.NOT_SET, view("LLM_BASE_URL").status());
    }

    @Test
    public void visionFramer_withVisionOff_warns() {
        prodFile.put("PHOTO_FRAMER", "VISION");

        assertEquals(Status.WARNING, view("PHOTO_FRAMER").status());

        defaults.put("llm.visionEnabled", "true");

        assertEquals(Status.OK, view("PHOTO_FRAMER").status());
    }

    @Test
    public void datasourcePart_readsEnvKeyOrDefault() {
        assertEquals("localhost", view("SPRING_DATASOURCE_HOST").value());
        assertEquals("Default", view("SPRING_DATASOURCE_HOST").source());

        systemEnv.put("SPRING_DATASOURCE_HOST", "mysql");

        assertEquals("mysql", view("SPRING_DATASOURCE_HOST").value());
        assertEquals("Environment variable", view("SPRING_DATASOURCE_HOST").source());
    }

    @Test
    public void groups_keepCatalogOrder() {
        List<String> groups = List.copyOf(new SettingsService(environment).getSettingsByGroup().keySet());

        assertEquals("Server", groups.get(0));
        assertEquals("Scheduler", groups.get(groups.size() - 1));
    }
}
