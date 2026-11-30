package com.occlet.issuance.architecture;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds Luhn-valid 13 to 19 digit sequences, optionally separated by single spaces or dashes
 * (amendment A11). A plain 13-digit run that is a plausible epoch-millisecond time, between 2001 and
 * 2100, is not a card number: physical journeys carry such times (consent, card expiry) in history,
 * and about one in ten would pass Luhn by chance. UUIDs are ignored too (A11, refined in Milestone 4).
 */
final class CardNumberScanner {
    private static final Pattern CANDIDATE = Pattern.compile("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?!\\d)");

    /**
     * Temporal generates activity, update and event IDs as UUIDs. Their dash-separated digit groups can
     * form a Luhn-valid run by chance, and a card number never has UUID shape, so UUIDs are removed first.
     */
    private static final Pattern UUID_SHAPE = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private CardNumberScanner() {}

    private static String withoutUuids(String text) {
        return UUID_SHAPE.matcher(text).replaceAll("<uuid>");
    }

    /** Returns masked matches, so a failing test never prints a full card number. */
    static List<String> findCardNumbers(String input) {
        String text = withoutUuids(input);
        List<String> found = new ArrayList<>();
        Matcher matcher = CANDIDATE.matcher(text);
        while (matcher.find()) {
            String digits = matcher.group().replaceAll("[ -]", "");
            if (passesLuhn(digits) && !isEpochMillis(matcher.group())) {
                found.add("*".repeat(digits.length() - 4) + digits.substring(digits.length() - 4));
            }
        }
        return found;
    }

    /** For a failing test: each match masked, with the text around it, to show where it came from. */
    static List<String> contexts(String input) {
        String text = withoutUuids(input);
        List<String> found = new ArrayList<>();
        Matcher matcher = CANDIDATE.matcher(text);
        while (matcher.find()) {
            String digits = matcher.group().replaceAll("[ -]", "");
            if (passesLuhn(digits) && !isEpochMillis(matcher.group())) {
                String before = text.substring(Math.max(0, matcher.start() - 60), matcher.start()).replaceAll("\s+", " ");
                found.add(before + "[" + digits.length() + " digits]");
            }
        }
        return found;
    }

    static final long EPOCH_MILLIS_FROM = 978_307_200_000L; // 2001-01-01
    static final long EPOCH_MILLIS_TO = 4_102_444_800_000L; // 2100-01-01

    static boolean isEpochMillis(String match) {
        if (match.length() != 13 || !match.chars().allMatch(Character::isDigit)) {
            return false;
        }
        long value = Long.parseLong(match);
        return value >= EPOCH_MILLIS_FROM && value < EPOCH_MILLIS_TO;
    }

    static boolean passesLuhn(String digits) {
        int sum = 0;
        boolean doubled = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int digit = digits.charAt(i) - '0';
            if (doubled) {
                digit = digit * 2 > 9 ? digit * 2 - 9 : digit * 2;
            }
            sum += digit;
            doubled = !doubled;
        }
        return sum % 10 == 0;
    }
}
