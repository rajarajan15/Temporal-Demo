package com.occlet.issuance.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CardNumberScannerTest {
    @Test
    void findsAndMasksPlainCardNumber() {
        assertEquals(List.of("************1111"),
                CardNumberScanner.findCardNumbers("pan=4111111111111111;"));
    }

    @Test
    void findsSeparatedCardNumber() {
        assertEquals(1, CardNumberScanner.findCardNumbers("4111 1111-1111 1111").size());
    }

    @Test
    void ignoresMillisecondTimestamp() {
        assertTrue(CardNumberScanner.findCardNumbers("startedAt=1700000000000").isEmpty());
    }

    @Test
    void ignoresShortAndOverlongDigitRuns() {
        assertTrue(CardNumberScanner.findCardNumbers("411111111111").isEmpty());
        assertTrue(CardNumberScanner.findCardNumbers("41111111111111111111").isEmpty());
    }

    @Test
    void ignoresEpochMillisecondTimesThatHappenToPassLuhn() {
        long time = 1_700_000_000_000L;
        while (!CardNumberScanner.passesLuhn(Long.toString(time))) {
            time++;
        }
        assertTrue(CardNumberScanner.findCardNumbers("consentAtMillis " + time).isEmpty());
        // A 16-digit card number is still found, and so is a 13-digit one outside the time range.
        assertFalse(CardNumberScanner.findCardNumbers("pan 4111111111111111").isEmpty());
        assertFalse(CardNumberScanner.findCardNumbers("pan 4222222222222").isEmpty());
    }

    @Test
    void ignoresDigitRunsInsideUuids() {
        assertTrue(CardNumberScanner.findCardNumbers("activity_id: \"28779012-0412-3456-8a0b-c1d2e3f4a5b6\"").isEmpty());
        assertFalse(CardNumberScanner.findCardNumbers("activity_id: 4111-1111-1111-1111").isEmpty());
    }
}
