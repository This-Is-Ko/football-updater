package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.datasource.DataSourceParser;
import com.ko.footballupdater.datasource.FbrefDataSource;
import com.ko.footballupdater.datasource.FotmobDataSource;
import com.ko.footballupdater.models.CheckedStatus;
import com.ko.footballupdater.models.DataSource;
import com.ko.footballupdater.models.DataSourceSiteName;
import com.ko.footballupdater.models.DataSourceType;
import com.ko.footballupdater.models.Player;
import com.ko.footballupdater.models.PlayerMatchPerformanceStats;
import com.ko.footballupdater.services.ParsingService;
import com.ko.footballupdater.utils.PageFetcher;
import com.ko.footballupdater.utils.SiteBlockedException;
import org.jsoup.HttpStatusException;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ParsingServiceTest {

    @InjectMocks
    private ParsingService parsingService;

    private DataSourceParser fbrefDataSource = mock(FbrefDataSource.class);

    private DataSourceParser fotmobDataSource = mock(FotmobDataSource.class);

    private List<DataSourceParser> dataSourceParsers = new ArrayList<>(){{
        add(fbrefDataSource);
        add(fotmobDataSource);
    }};

    private List<DataSourceSiteName> dataSourcePriority = new ArrayList<>(){{
        add(DataSourceSiteName.FOTMOB);
        add(DataSourceSiteName.FBREF);
    }};

    @Mock
    private PageFetcher pageFetcher;

    @BeforeEach
    void setUp() throws IOException {
        MockitoAnnotations.openMocks(this);
        ReflectionTestUtils.setField(parsingService, "dataSourceParsers", dataSourceParsers);
        ReflectionTestUtils.setField(parsingService, "dataSourcePriority", dataSourcePriority);

        when(pageFetcher.fetch(anyString())).thenReturn(new Document("url"));

        when(fotmobDataSource.parsePlayerMatchData(any(Player.class), any(Document.class), anyString(), anyBoolean())).thenReturn(new PlayerMatchPerformanceStats(DataSourceSiteName.FOTMOB));
        when(fotmobDataSource.getDataSourceSiteName()).thenReturn(DataSourceSiteName.FOTMOB);
        when(fotmobDataSource.resolvePlayerDataUrl(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(fbrefDataSource.resolvePlayerDataUrl(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(fbrefDataSource.parsePlayerMatchData(any(Player.class), any(Document.class), anyString(), anyBoolean())).thenReturn(new PlayerMatchPerformanceStats(DataSourceSiteName.FBREF));
        when(fbrefDataSource.getDataSourceSiteName()).thenReturn(DataSourceSiteName.FBREF);
    }

    @Test
    void testParsePlayerMatchData_MultipleDataSourcesAvailable_Successful() throws InterruptedException {
        // Priority FOTMOB, FBREF
        // return FOTMOB successful
        Set<DataSource> dataSources = new HashSet<>();
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FBREF, "url"));
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FOTMOB, "url"));
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        PlayerMatchPerformanceStats result = parsingService.parsePlayerMatchData(testPlayer);

        assertNotNull(result);
        assertEquals(DataSourceSiteName.FOTMOB, result.getDataSourceSiteName());
    }

    @Test
    void testParsePlayerMatchData_MultipleDataSourcesAvailableForPlayer_DifferentOrder_Successful() throws InterruptedException {
        // Priority FOTMOB, FBREF
        // User datasource order is FBREF, FOTMOB
        // return FOTMOB successful
        Set<DataSource> dataSources = new HashSet<>();
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FOTMOB, "url"));
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FBREF, "url"));
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        PlayerMatchPerformanceStats result = parsingService.parsePlayerMatchData(testPlayer);

        assertNotNull(result);
        assertEquals(DataSourceSiteName.FOTMOB, result.getDataSourceSiteName());
    }


    @Test
    void testParsePlayerMatchData_MultipleDataSourcesAvailable_DifferentPriorityOrder_Successful() throws InterruptedException {
        dataSourcePriority = new ArrayList<>(){{
            add(DataSourceSiteName.FBREF);
            add(DataSourceSiteName.FOTMOB);
        }};
        ReflectionTestUtils.setField(parsingService, "dataSourcePriority", dataSourcePriority);
        // Priority FBREF, FOTMOB
        // return FBREF successful
        Set<DataSource> dataSources = new HashSet<>();
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FBREF, "url"));
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FOTMOB, "url"));
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        PlayerMatchPerformanceStats result = parsingService.parsePlayerMatchData(testPlayer);

        assertNotNull(result);
        assertEquals(DataSourceSiteName.FBREF, result.getDataSourceSiteName());
    }

    @Test
    void testParsePlayerMatchData_OneDataSourceAvailable_FOTMOB_Successful() throws InterruptedException {
        // Priority FOTMOB, FBREF
        // User datasource order is FOTMOB
        // return FOTMOB successful
        Set<DataSource> dataSources = new HashSet<>();
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FOTMOB, "url"));
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        PlayerMatchPerformanceStats result = parsingService.parsePlayerMatchData(testPlayer);

        assertNotNull(result);
        assertEquals(DataSourceSiteName.FOTMOB, result.getDataSourceSiteName());
    }

    @Test
    void testParsePlayerMatchData_OneDataSourcesAvailable_FBREF_Successful() throws InterruptedException {
        // Priority FOTMOB, FBREF
        // User datasource order is FBREF
        // return FBREF successful
        Set<DataSource> dataSources = new HashSet<>();
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FBREF, "url"));
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        PlayerMatchPerformanceStats result = parsingService.parsePlayerMatchData(testPlayer);

        assertNotNull(result);
        assertEquals(DataSourceSiteName.FBREF, result.getDataSourceSiteName());
    }

    @Test
    void testParsePlayerMatchData_MultipleDataSourcesAvailable_PriorityFails_Fallback_Successful() throws InterruptedException {
        when(fotmobDataSource.parsePlayerMatchData(any(Player.class), any(Document.class), anyString(), anyBoolean())).thenReturn(null);
        // Priority FOTMOB, FBREF
        // FOTMOB failes, fallback to FBREF
        // return FOTMOB successful
        Set<DataSource> dataSources = new HashSet<>();
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FBREF, "url"));
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FOTMOB, "url"));
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        PlayerMatchPerformanceStats result = parsingService.parsePlayerMatchData(testPlayer);

        assertNotNull(result);
        assertEquals(DataSourceSiteName.FBREF, result.getDataSourceSiteName());
    }

    @Test
    void testParsePlayerMatchData_NoDataSource_Unsuccessful() throws InterruptedException {
        // Priority FOTMOB, FBREF
        // return null
        Set<DataSource> dataSources = new HashSet<>();
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        PlayerMatchPerformanceStats result = parsingService.parsePlayerMatchData(testPlayer);

        assertNull(result);
    }

    @Test
    void testParsePlayerMatchData_MultipleDataSourcesAvailable_AllDataSourcesFail_Unsuccessful() throws InterruptedException {
        when(fotmobDataSource.parsePlayerMatchData(any(Player.class), any(Document.class), anyString(), anyBoolean())).thenReturn(null);
        when(fbrefDataSource.parsePlayerMatchData(any(Player.class), any(Document.class), anyString(), anyBoolean())).thenReturn(null);
        // Priority FOTMOB, FBREF
        // FOTMOB failes, fallback to FBREF also fails
        // return null
        Set<DataSource> dataSources = new HashSet<>();
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FBREF, "url"));
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FOTMOB, "url"));
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        PlayerMatchPerformanceStats result = parsingService.parsePlayerMatchData(testPlayer);

        assertNull(result);
    }

    @Test
    void testParsePlayerMatchData_ErrorFromJsoupConnect_AllDataSources_Unsuccessful() throws IOException, InterruptedException {
        when(pageFetcher.fetch(anyString())).thenThrow(new IOException("error"));

        Set<DataSource> dataSources = new HashSet<>();
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FBREF, "FBREF url"));
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FOTMOB, "FOTMOB url"));
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        PlayerMatchPerformanceStats result = parsingService.parsePlayerMatchData(testPlayer);

        assertNull(result);
    }

    @Test
    void testParsePlayerMatchData_PrioritySiteBlocked_FallsBackToNextDataSource() throws Exception {
        // Priority FOTMOB, FBREF. Fotmob is paused after a 429, so FBREF is used
        when(pageFetcher.fetch("FOTMOB url")).thenThrow(new SiteBlockedException("fotmob.com", 429, "FOTMOB url", Instant.now().plusSeconds(60)));
        Set<DataSource> dataSources = new HashSet<>();
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FBREF, "FBREF url"));
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FOTMOB, "FOTMOB url"));
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        PlayerMatchPerformanceStats result = parsingService.parsePlayerMatchData(testPlayer);

        assertNotNull(result);
        assertEquals(DataSourceSiteName.FBREF, result.getDataSourceSiteName());
    }

    @Test
    void testParsePlayerMatchData_OtherHttpError_DoesNotFallBack() throws Exception {
        when(pageFetcher.fetch("FOTMOB url")).thenThrow(new HttpStatusException("not found", 404, "FOTMOB url"));
        Set<DataSource> dataSources = new HashSet<>();
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FBREF, "FBREF url"));
        dataSources.add(new DataSource(DataSourceType.PLAYER, DataSourceSiteName.FOTMOB, "FOTMOB url"));
        Player testPlayer = new Player(0, "Test Player Name", null, new Date(), null, dataSources, new CheckedStatus(0, DataSourceSiteName.FBREF));

        assertNull(parsingService.parsePlayerMatchData(testPlayer));
    }

}
