package com.occlet.issuance.mock;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * Fake card numbers (step 20): from the product's own range, unique, with a valid check digit. The
 * ranges start with 9999, which no card network uses. A number is never given out twice, even after
 * its card closes. Only {@link ProcessorStore} may hold one. Guarded by that class's lock.
 */
final class CardNumbers {
    private static final String DEFAULT_RANGE = "999999";
    private static final Map<String, String> RANGES = Map.of(
            "PHYSICAL_DEBIT_STANDARD", "999910",
            "PHYSICAL_DEBIT_PREMIUM", "999911",
            "PHYSICAL_CREDIT_STANDARD", "999920",
            "PHYSICAL_CREDIT_PREMIUM", "999921");

    private final RandomGenerator random;
    private final Set<String> taken = new HashSet<>();

    CardNumbers(RandomGenerator random) {
        this.random = random;
    }

    String reserve(String productCode) {
        String range = productCode == null ? DEFAULT_RANGE : RANGES.getOrDefault(productCode, DEFAULT_RANGE);
        String number;
        do {
            number = withCheckDigit(range);
        } while (!taken.add(number));
        return number;
    }

    private String withCheckDigit(String range) {
        StringBuilder number = new StringBuilder(range);
        for (int i = 0; i < 9; i++) {
            number.append(random.nextInt(10));
        }
        int sum = 0;
        for (int i = 0; i < number.length(); i++) {
            int digit = number.charAt(number.length() - 1 - i) - '0';
            sum += i % 2 == 0 ? (digit * 2 > 9 ? digit * 2 - 9 : digit * 2) : digit;
        }
        return number.append((10 - sum % 10) % 10).toString();
    }
}
