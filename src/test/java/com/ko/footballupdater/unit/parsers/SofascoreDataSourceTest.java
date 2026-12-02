package com.ko.footballupdater.unit.parsers;

import com.ko.footballupdater.datasource.SofascoreDataSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class SofascoreDataSourceTest {

    private final SofascoreDataSource sofascoreDataSource = new SofascoreDataSource();

    @Test
    public void resolvePlayerDataUrl_oldApiHost_usesCurrentHost() {
        assertEquals("https://www.sofascore.com/api/v1/player/154933/events/last/0",
                sofascoreDataSource.resolvePlayerDataUrl("https://api.sofascore.com/api/v1/player/154933/events/last/0"));
    }

    @Test
    public void resolvePlayerDataUrl_currentHost_unchanged() {
        String url = "https://www.sofascore.com/api/v1/player/2217964/events/last/0";
        assertEquals(url, sofascoreDataSource.resolvePlayerDataUrl(url));
    }

    @Test
    public void resolvePlayerDataUrl_webPageUrl_buildsApiUrl() {
        assertEquals("https://www.sofascore.com/api/v1/player/2217964/events/last/0",
                sofascoreDataSource.resolvePlayerDataUrl("https://www.sofascore.com/football/player/daniela-galic/2217964"));
    }

    @Test
    public void resolvePlayerDataUrl_noPlayerId_returnsStoredUrl() {
        String url = "https://www.sofascore.com/team/football/australia/7410";
        assertEquals(url, sofascoreDataSource.resolvePlayerDataUrl(url));
    }
}
