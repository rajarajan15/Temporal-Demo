package com.occlet.issuance.mock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Random;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

/** Step 20: the right range, unique, and never outside the processor except for the last four digits. */
class CardNumbersTest {

    private static boolean passesLuhn(String number) {
        int sum = 0;
        for (int i = 0; i < number.length(); i++) {
            int digit = number.charAt(number.length() - 1 - i) - '0';
            sum += i % 2 == 1 ? (digit * 2 > 9 ? digit * 2 - 9 : digit * 2) : digit;
        }
        return sum % 10 == 0;
    }

    @Test
    void eachProductHasItsOwnRange() {
        CardNumbers numbers = new CardNumbers(new Random(1));
        Map.of("PHYSICAL_DEBIT_STANDARD", "999910", "PHYSICAL_DEBIT_PREMIUM", "999911",
                "PHYSICAL_CREDIT_STANDARD", "999920", "PHYSICAL_CREDIT_PREMIUM", "999921",
                "VIRTUAL_STANDARD", "999999").forEach((product, range) -> {
            String number = numbers.reserve(product);
            assertTrue(number.startsWith(range), product);
            assertEquals(16, number.length());
            assertTrue(passesLuhn(number), product);
        });
        assertTrue(numbers.reserve(null).startsWith("999999"));
    }

    @Test
    void aNumberAlreadyTakenIsNotUsedAgain() {
        // Nine zeros twice, so the second attempt clashes, then nine ones.
        int[] calls = {0};
        RandomGenerator scripted = new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }

            @Override
            public int nextInt(int bound) {
                return calls[0]++ < 18 ? 0 : 1;
            }
        };
        CardNumbers numbers = new CardNumbers(scripted);
        String first = numbers.reserve("PHYSICAL_DEBIT_STANDARD");
        String second = numbers.reserve("PHYSICAL_DEBIT_STANDARD");
        assertNotEquals(first, second);
        assertEquals(27, calls[0], "the clash should have been retried");
    }

    @Test
    void onlyTheLastFourDigitsLeaveTheProcessor() {
        String expected = new CardNumbers(new Random(7)).reserve("PHYSICAL_DEBIT_STANDARD");
        ProcessorStore store = new ProcessorStore(new CardNumbers(new Random(7)));
        ProcessorStore.Created created = store.createPhysical("bank-a:r1:reserveCardNumber",
                Map.of("fundingType", "DEBIT", "productCode", "PHYSICAL_DEBIT_STANDARD", "customerRef", "c-1"));
        assertEquals(expected.substring(12), store.view("bank-a", created.cardId()).last4());

        String replies = created + " " + store.view("bank-a", created.cardId()) + store.byCustomer("bank-a", "c-1")
                + store.expireSoon("bank-a", created.cardId(), 60) + store.list("bank-a");
        // Nothing but the last four, so no other part of the number either.
        assertFalse(replies.contains(expected.substring(6)), "the account part must not leave the processor");
        assertFalse(replies.contains(expected.substring(0, 6)), "the range must not leave the processor");
    }

    @Test
    void theNumberIsKeptOrChangedWithTheCard() {
        ProcessorStore store = new ProcessorStore(new CardNumbers(new Random(3)));
        String old = store.createPhysical("bank-a:r1:reserveCardNumber",
                Map.of("fundingType", "DEBIT", "productCode", "PHYSICAL_DEBIT_STANDARD")).cardId();
        String replacement = store.createPhysical("bank-a:r2:createReplacementRecord",
                Map.of("oldCardId", old, "keepNumber", "true")).cardId();
        String reissue = store.createPhysical("bank-a:r3:createNewCard",
                Map.of("oldCardId", replacement, "keepNumber", "false")).cardId();
        String first = store.view("bank-a", old).last4();
        assertEquals(first, store.view("bank-a", replacement).last4());
        assertNotEquals(first, store.view("bank-a", reissue).last4());
    }
}
