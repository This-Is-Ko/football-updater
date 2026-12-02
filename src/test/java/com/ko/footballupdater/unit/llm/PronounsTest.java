package com.ko.footballupdater.unit.llm;

import com.ko.footballupdater.configuration.InstagramPostProperies;
import com.ko.footballupdater.configuration.LlmProperties;
import com.ko.footballupdater.llm.CaptionAgent;
import com.ko.footballupdater.llm.CaptionValidator;
import com.ko.footballupdater.llm.EditorAgent;
import com.ko.footballupdater.llm.EditorDecisionValidator;
import com.ko.footballupdater.llm.models.CaptionResponse;
import com.ko.footballupdater.llm.models.EditorPostDecision;
import com.ko.footballupdater.llm.models.EditorPostType;
import com.ko.footballupdater.llm.models.EditorResponse;
import com.ko.footballupdater.llm.models.EditorResult;
import com.ko.footballupdater.models.CaptionSource;
import com.ko.footballupdater.models.Player;
import com.ko.footballupdater.models.Post;
import com.ko.footballupdater.repositories.PlayerRepository;
import com.ko.footballupdater.request.UpdatePlayerRequest;
import com.ko.footballupdater.services.PerformanceAnalysisService;
import com.ko.footballupdater.services.PlayerService;
import com.ko.footballupdater.utils.Pronouns;
import com.ko.footballupdater.utils.StatFieldHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class PronounsTest {

    private static final String HASHTAGS = "\n\n#tags";

    private StubLlmClient llmClient;
    private InstagramPostProperies instagramPostProperies;
    private CaptionAgent captionAgent;
    private Post post;
    private final Set<String> knownNames = Set.of("Jamie Rivers", "Northfield FC", "Southport United");

    @BeforeEach
    public void setup() {
        llmClient = new StubLlmClient();
        instagramPostProperies = new InstagramPostProperies();
        instagramPostProperies.setDefaultPronouns("she/her");
        captionAgent = new CaptionAgent();
        ReflectionTestUtils.setField(captionAgent, "llmClient", llmClient);
        ReflectionTestUtils.setField(captionAgent, "llmProperties", new LlmProperties());
        ReflectionTestUtils.setField(captionAgent, "resourceLoader", new DefaultResourceLoader());
        ReflectionTestUtils.setField(captionAgent, "instagramPostProperies", instagramPostProperies);
        post = LlmTestData.post(1, "Jamie Rivers");
    }

    @Test
    public void captionPrompt_containsPronounsAndCompetition() {
        llmClient.thenReturn(new CaptionResponse("{player} with 2 goals for {team}"));

        captionAgent.generateCaption(post, List.of(), HASHTAGS, knownNames);

        String system = llmClient.calls.get(0).systemPrompt();
        assertTrue(system.contains("The player is {player}, pronouns she/her."), system);
        assertTrue(system.contains("This account covers women's football."));
        assertTrue(llmClient.calls.get(0).userPrompt().contains("\"pronouns\" : \"she/her\""));
    }

    @Test
    public void caption_wrongPronoun_retriedThenAccepted() {
        llmClient.thenReturn(new CaptionResponse("{player} made his mark with 2 goals"))
                .thenReturn(new CaptionResponse("{player} made her mark with 2 goals"));

        CaptionAgent.CaptionResult result = captionAgent.generateCaption(post, List.of(), HASHTAGS, knownNames);

        assertEquals(CaptionSource.LLM, result.source());
        assertEquals("Jamie Rivers made her mark with 2 goals" + HASHTAGS, result.caption());
        assertTrue(llmClient.calls.get(1).userPrompt().contains("Pronouns that don't match the player's (she/her): his"));
    }

    @Test
    public void caption_wrongPronounTwice_templateCaption() {
        llmClient.thenReturn(new CaptionResponse("He scored 2 for {team}"))
                .thenReturn(new CaptionResponse("{player} and his 2 goals"));

        assertEquals(CaptionSource.TEMPLATE, captionAgent.generateCaption(post, List.of(), HASHTAGS, knownNames).source());
    }

    @Test
    public void caption_playerOverrideHeHim_promptAndValidatorFollowIt() {
        post.getPlayer().setPronouns("he/him");
        llmClient.thenReturn(new CaptionResponse("{player} made her mark with 2 goals"))
                .thenReturn(new CaptionResponse("{player} made his mark with 2 goals"));

        CaptionAgent.CaptionResult result = captionAgent.generateCaption(post, List.of(), HASHTAGS, knownNames);

        assertTrue(llmClient.calls.get(0).systemPrompt().contains("pronouns he/him"));
        assertEquals(CaptionSource.LLM, result.source());
        assertEquals("Jamie Rivers made his mark with 2 goals" + HASHTAGS, result.caption());
    }

    @Test
    public void validator_pronounSets() {
        Map<String, String> placeholders = new LinkedHashMap<>();
        placeholders.put("player", "Jamie Rivers");
        Set<String> numbers = StatFieldHelper.allowedNumbers(post);

        assertFalse(CaptionValidator.validate("{player} and his 2 goals", placeholders, numbers, knownNames, HASHTAGS, "she/her").isEmpty());
        assertFalse(CaptionValidator.validate("What a game. He was everywhere", placeholders, numbers, knownNames, HASHTAGS, "she/her").isEmpty());
        assertTrue(CaptionValidator.validate("{player} and her 2 goals, she was everywhere", placeholders, numbers, knownNames, HASHTAGS, "she/her").isEmpty());
        // They/their is ambiguous (the team), never rejected
        assertTrue(CaptionValidator.validate("{player} scored 2 and they won", placeholders, numbers, knownNames, HASHTAGS, "she/her").isEmpty());
        assertFalse(CaptionValidator.validate("{player} and her 2 goals", placeholders, numbers, knownNames, HASHTAGS, "he/him").isEmpty());
        assertTrue(CaptionValidator.validate("{player} and his 2 goals", placeholders, numbers, knownNames, HASHTAGS, "they/them").isEmpty());
        // "this", "here", "where" aren't pronouns
        assertTrue(CaptionValidator.validate("This is where {player} shines, here with 2 goals", placeholders, numbers, knownNames, HASHTAGS, "she/her").isEmpty());
    }

    @Test
    public void pronounsHelper() {
        assertEquals("she/her", Pronouns.forPlayer(new Player("A"), null));
        assertEquals("he/him", Pronouns.forPlayer(new Player("A"), "he/him"));
        Player override = new Player("B");
        override.setPronouns("They/Them");
        assertEquals("they/them", Pronouns.forPlayer(override, "she/her"));
        assertEquals(Set.of("he", "him", "his", "himself"), Pronouns.contradicting("she/they"));
        assertTrue(Pronouns.contradicting("they/them").isEmpty());
        assertEquals("This account covers women's football.", Pronouns.competitionContext("she/her"));
        assertEquals("", Pronouns.competitionContext("they/them"));
        assertTrue(Pronouns.isValid("she/her"));
        assertTrue(Pronouns.isValid("she/they"));
        assertFalse(Pronouns.isValid("she"));
        assertFalse(Pronouns.isValid("<script>"));
    }

    @Test
    public void editor_promptHasContextAndCandidatePronouns_wrongPronounReasonReplaced() {
        EditorAgent editor = new EditorAgent();
        LlmProperties llmProperties = new LlmProperties();
        ReflectionTestUtils.setField(editor, "llmClient", llmClient);
        ReflectionTestUtils.setField(editor, "llmProperties", llmProperties);
        ReflectionTestUtils.setField(editor, "performanceAnalysisService", new PerformanceAnalysisService());
        ReflectionTestUtils.setField(editor, "instagramPostProperies", instagramPostProperies);
        Post other = LlmTestData.post(2, "Casey Moor");
        other.getPlayer().setPronouns("he/him");
        llmClient.thenReturn(new EditorResponse(List.of(
                new EditorPostDecision(1, true, EditorPostType.STANDOUT, List.of("goals"), "He scored 2 goals"),
                new EditorPostDecision(2, true, EditorPostType.ALL_STAT, List.of(), "His 2 goals were solid")), List.of()));

        EditorResult result = editor.decide(List.of(post, other), List.of());

        assertTrue(llmClient.calls.get(0).systemPrompt().contains("This account covers women's football."));
        assertTrue(llmClient.calls.get(0).systemPrompt().contains("pronouns in their candidate's \"pronouns\" field"));
        String user = llmClient.calls.get(0).userPrompt();
        assertTrue(user.contains("\"pronouns\" : \"she/her\""));
        assertTrue(user.contains("\"pronouns\" : \"he/him\""));
        assertTrue(result.decisions().get(1).reason().contains("wrong pronouns"));
        assertEquals("His 2 goals were solid", result.decisions().get(2).reason());
    }

    @Test
    public void editorValidator_withoutPronouns_noCheck() {
        EditorResult result = EditorDecisionValidator.validate(new EditorResponse(List.of(
                new EditorPostDecision(1, true, EditorPostType.ALL_STAT, List.of(), "He scored")), List.of()), Map.of(1, post), Set.of(1));
        assertEquals("He scored", result.decisions().get(1).reason());
    }

    @Test
    public void playerUpdate_setsValidatesAndClearsPronouns() {
        PlayerService playerService = new PlayerService();
        PlayerRepository repository = mock(PlayerRepository.class);
        ReflectionTestUtils.setField(playerService, "playerRepository", repository);
        Player player = new Player("Jamie Rivers");
        player.setId(5);
        when(repository.findById(5)).thenReturn(Optional.of(player));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        UpdatePlayerRequest request = new UpdatePlayerRequest();
        request.setPronouns(" He/Him ");
        assertEquals("he/him", playerService.updatePlayer(5, request).getPronouns());

        request.setPronouns("not pronouns");
        assertThrows(IllegalArgumentException.class, () -> playerService.updatePlayer(5, request));

        request.setPronouns("");
        assertNull(playerService.updatePlayer(5, request).getPronouns());
    }
}
