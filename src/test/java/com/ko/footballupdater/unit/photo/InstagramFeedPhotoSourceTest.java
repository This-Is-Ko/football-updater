package com.ko.footballupdater.unit.photo;

import com.ko.footballupdater.configuration.PhotoProperties;
import com.ko.footballupdater.models.Match;
import com.ko.footballupdater.models.PhotoPermission;
import com.ko.footballupdater.models.PhotoSourceAccount;
import com.ko.footballupdater.models.Player;
import com.ko.footballupdater.models.Team;
import com.ko.footballupdater.photo.InstagramFeedPhotoSource;
import com.ko.footballupdater.photo.InstagramGraphClient;
import com.ko.footballupdater.photo.InstagramGraphClient.IgImage;
import com.ko.footballupdater.photo.InstagramGraphClient.IgPost;
import com.ko.footballupdater.photo.PhotoCandidate;
import com.ko.footballupdater.repositories.PhotoSourceAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class InstagramFeedPhotoSourceTest {

    private static final Instant MATCH_DAY = Instant.parse("2026-11-29T00:00:00Z");

    private InstagramFeedPhotoSource source;
    private PhotoSourceAccountRepository repository;
    private InstagramGraphClient graphClient;
    private PhotoProperties photoProperties;
    private Player player;
    private Match match;

    @BeforeEach
    public void setup() {
        source = new InstagramFeedPhotoSource();
        repository = mock(PhotoSourceAccountRepository.class);
        graphClient = mock(InstagramGraphClient.class);
        photoProperties = new PhotoProperties();
        ReflectionTestUtils.setField(source, "accountRepository", repository);
        ReflectionTestUtils.setField(source, "graphClient", graphClient);
        ReflectionTestUtils.setField(source, "photoProperties", photoProperties);
        player = new Player("Jamie Rivers");
        player.setTeam(new Team(5, "Northfield FC"));
        match = new Match("https://example.com/m", Date.from(MATCH_DAY), "Northfield FC", "Southport United", "Northfield FC");
    }

    private static PhotoSourceAccount account(String username, PhotoPermission permission, Integer teamId) {
        return new PhotoSourceAccount(username, permission, teamId);
    }

    private static IgPost post(String id, String caption, Instant at, int slides) {
        List<IgImage> images = new java.util.ArrayList<>();
        for (int i = 0; i < slides; i++) {
            images.add(new IgImage("https://cdn.example/" + id + "_" + i + ".jpg", i));
        }
        return new IgPost(id, caption, "https://www.instagram.com/p/" + id + "/", Date.from(at), images);
    }

    @Test
    public void findCandidates_laterSlidesBeforeCover_andPermissionAndCreditSet() throws Exception {
        when(repository.findByEnabledTrue()).thenReturn(List.of(account("matildas", PhotoPermission.OFFICIAL, null)));
        when(graphClient.accountPosts(eq("matildas"), anyInt())).thenReturn(List.of(
                post("a", "Full time!", MATCH_DAY.plus(Duration.ofHours(12)), 3)));

        List<PhotoCandidate> candidates = source.findCandidates(player, match);

        assertEquals(List.of("https://cdn.example/a_1.jpg", "https://cdn.example/a_2.jpg", "https://cdn.example/a_0.jpg"),
                candidates.stream().map(PhotoCandidate::url).toList());
        PhotoCandidate first = candidates.get(0);
        assertEquals(PhotoPermission.OFFICIAL, first.permission());
        assertEquals("matildas", first.account());
        assertEquals("📸 @matildas", first.licence());
        assertEquals("https://www.instagram.com/p/a/", first.pageUrl());
        assertEquals(InstagramFeedPhotoSource.NAME, first.sourceName());
    }

    @Test
    public void findCandidates_preferLaterSlidesOff_keepsCoverFirst() throws Exception {
        photoProperties.getInstagram().setPreferLaterSlides(false);
        when(repository.findByEnabledTrue()).thenReturn(List.of(account("matildas", PhotoPermission.OFFICIAL, null)));
        when(graphClient.accountPosts(eq("matildas"), anyInt())).thenReturn(List.of(
                post("a", "Full time!", MATCH_DAY.plus(Duration.ofHours(12)), 2)));

        assertEquals("https://cdn.example/a_0.jpg", source.findCandidates(player, match).get(0).url());
    }

    @Test
    public void findCandidates_noAskingAccountsFirst_thenPostsNamingThePlayer() throws Exception {
        when(repository.findByEnabledTrue()).thenReturn(List.of(
                account("fanphotos", PhotoPermission.ASK_FIRST, null),
                account("northfieldfc", PhotoPermission.OFFICIAL, 5)));
        when(graphClient.accountPosts(eq("fanphotos"), anyInt())).thenReturn(List.of(
                post("fan", "Jamie Rivers!!", MATCH_DAY.plus(Duration.ofHours(10)), 1)));
        when(graphClient.accountPosts(eq("northfieldfc"), anyInt())).thenReturn(List.of(
                post("other", "Great win", MATCH_DAY.plus(Duration.ofHours(14)), 1),
                post("named", "What a brace from RIVERS", MATCH_DAY.plus(Duration.ofHours(11)), 1)));

        List<String> urls = source.findCandidates(player, match).stream().map(PhotoCandidate::url).toList();

        assertEquals(List.of("https://cdn.example/named_0.jpg", "https://cdn.example/other_0.jpg", "https://cdn.example/fan_0.jpg"), urls);
    }

    @Test
    public void findCandidates_skipsPostsOutsideTheMatchWindow() throws Exception {
        when(repository.findByEnabledTrue()).thenReturn(List.of(account("matildas", PhotoPermission.OFFICIAL, null)));
        when(graphClient.accountPosts(eq("matildas"), anyInt())).thenReturn(List.of(
                post("before", "Matchday", MATCH_DAY.minus(Duration.ofDays(2)), 1),
                post("during", "Matchday", MATCH_DAY.plus(Duration.ofHours(20)), 1),
                post("after", "Training", MATCH_DAY.plus(Duration.ofDays(6)), 1)));

        List<String> urls = source.findCandidates(player, match).stream().map(PhotoCandidate::url).toList();

        assertEquals(List.of("https://cdn.example/during_0.jpg"), urls);
    }

    @Test
    public void findCandidates_notesPerAccount() throws Exception {
        when(repository.findByEnabledTrue()).thenReturn(List.of(
                account("matildas", PhotoPermission.OFFICIAL, null),
                account("broken", PhotoPermission.OFFICIAL, null),
                account("otherclub", PhotoPermission.OFFICIAL, 99)));
        when(graphClient.accountPosts(eq("matildas"), anyInt())).thenReturn(List.of(
                post("during", "Matchday", MATCH_DAY.plus(Duration.ofHours(20)), 2),
                post("after", "Training", MATCH_DAY.plus(Duration.ofDays(6)), 1)));
        when(graphClient.accountPosts(eq("broken"), anyInt())).thenThrow(new RuntimeException("token expired"));
        List<String> notes = new java.util.ArrayList<>();

        source.findCandidates(player, match, notes);

        assertEquals(List.of(
                "@matildas: 2 recent posts, 1 from the match window, 2 photos",
                "@broken: unable to read (token expired)",
                "1 account(s) skipped, linked to another team"), notes);
    }

    @Test
    public void findCandidates_noAccounts_noted() {
        when(repository.findByEnabledTrue()).thenReturn(List.of());
        List<String> notes = new java.util.ArrayList<>();

        assertTrue(source.findCandidates(player, match, notes).isEmpty());
        assertEquals(List.of("No enabled accounts on the Photo Accounts page"), notes);
    }

    @Test
    public void findCandidates_teamAccountsOnlyForThatTeamsPlayers() throws Exception {
        when(repository.findByEnabledTrue()).thenReturn(List.of(account("otherclub", PhotoPermission.OFFICIAL, 99)));

        assertTrue(source.findCandidates(player, match).isEmpty());
        verify(graphClient, never()).accountPosts(anyString(), anyInt());
    }

    @Test
    public void findCandidates_hashtagPhotosAreAskFirstWithUnknownOwner() throws Exception {
        photoProperties.getInstagram().setHashtags(List.of("matildas", " "));
        when(repository.findByEnabledTrue()).thenReturn(List.of());
        when(graphClient.hashtagPosts(eq("matildas"), anyInt())).thenReturn(List.of(
                post("h", "#matildas", MATCH_DAY.plus(Duration.ofHours(9)), 1)));

        List<PhotoCandidate> candidates = source.findCandidates(player, match);

        assertEquals(1, candidates.size());
        assertEquals(PhotoPermission.ASK_FIRST, candidates.get(0).permission());
        assertNull(candidates.get(0).account());
        assertNull(candidates.get(0).licence());
    }

    @Test
    public void findCandidates_failingAccountIsSkipped_andCandidatesAreCapped() throws Exception {
        photoProperties.getInstagram().setMaxCandidates(2);
        when(repository.findByEnabledTrue()).thenReturn(List.of(
                account("broken", PhotoPermission.OFFICIAL, null),
                account("matildas", PhotoPermission.OFFICIAL, null)));
        when(graphClient.accountPosts(eq("broken"), anyInt())).thenThrow(new Exception("not a business account"));
        when(graphClient.accountPosts(eq("matildas"), anyInt())).thenReturn(List.of(
                post("a", "Full time", MATCH_DAY.plus(Duration.ofHours(12)), 5)));

        assertEquals(2, source.findCandidates(player, match).size());
    }
}
