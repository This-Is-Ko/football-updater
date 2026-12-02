package com.ko.footballupdater.utils;

import com.ko.footballupdater.models.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Player pronouns for the LLM prompts and the check that generated text uses them.
 */
public final class Pronouns {

    public static final String FALLBACK = "she/her";

    private static final Set<String> HE_SET = Set.of("he", "him", "his", "himself");
    private static final Set<String> SHE_SET = Set.of("she", "her", "hers", "herself");
    private static final Pattern WORD = Pattern.compile("\\b[\\p{L}']+\\b");
    private static final Pattern VALID = Pattern.compile("^[a-z]+(/[a-z]+){1,2}$");

    private Pronouns() {
    }

    /**
     * The player's own pronouns, else the account default, else she/her.
     */
    public static String forPlayer(Player player, String defaultPronouns) {
        if (player != null && player.getPronouns() != null && !player.getPronouns().isBlank()) {
            return player.getPronouns().trim().toLowerCase(Locale.ROOT);
        }
        if (defaultPronouns != null && !defaultPronouns.isBlank()) {
            return defaultPronouns.trim().toLowerCase(Locale.ROOT);
        }
        return FALLBACK;
    }

    /**
     * True for values like "she/her", "he/him" or "they/them".
     */
    public static boolean isValid(String pronouns) {
        return pronouns != null && pronouns.length() <= 32 && VALID.matcher(pronouns.trim().toLowerCase(Locale.ROOT)).matches();
    }

    /**
     * Third-person pronouns that contradict the given set. They/them is ambiguous in English (it can refer to the team),
     * so it is never treated as a contradiction, and a they/them player forbids nothing.
     */
    public static Set<String> contradicting(String pronouns) {
        List<String> parts = List.of(pronouns.toLowerCase(Locale.ROOT).split("/"));
        boolean she = parts.stream().anyMatch(SHE_SET::contains);
        boolean he = parts.stream().anyMatch(HE_SET::contains);
        if (she && !he) {
            return HE_SET;
        }
        if (he && !she) {
            return SHE_SET;
        }
        return Set.of();
    }

    /**
     * Words in the text that are pronouns from a contradicting set.
     */
    public static List<String> findContradicting(String text, String pronouns) {
        List<String> found = new ArrayList<>();
        Set<String> forbidden = contradicting(pronouns);
        if (text == null || forbidden.isEmpty()) {
            return found;
        }
        Matcher matcher = WORD.matcher(text);
        while (matcher.find()) {
            if (forbidden.contains(matcher.group().toLowerCase(Locale.ROOT))) {
                found.add(matcher.group());
            }
        }
        return found;
    }

    /**
     * Short context line for prompts, e.g. "This account covers women's football."
     */
    public static String competitionContext(String defaultPronouns) {
        Set<String> contradicting = contradicting(defaultPronouns == null ? FALLBACK : defaultPronouns);
        if (contradicting.equals(HE_SET)) {
            return "This account covers women's football.";
        }
        if (contradicting.equals(SHE_SET)) {
            return "This account covers men's football.";
        }
        return "";
    }
}
