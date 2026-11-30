package com.occlet.issuance.contracts;

/**
 * Bank policy for a physical journey, built by the API from tenant settings and passed as workflow
 * input, so workflows never read configuration. Waits that last days in real life are seconds here.
 * Every field is optional; {@link #resolved()} fills the defaults, so new fields never break old input.
 */
public record JourneyPolicy(
        Integer customerResponseSeconds,
        Integer partnerWaitSeconds,
        Integer activationWindowSeconds,
        Integer reminderSeconds,
        Integer otpConsentWindowSeconds,
        Integer controlsWindowSeconds,
        Integer firstUseWaitSeconds,
        Integer holdingPeriodSeconds,
        Integer maxDeliveryAttempts,
        Integer maxRemakes,
        Integer maxOtpAttempts,
        Integer renewalLeadSeconds,
        Boolean pinCarryOver,
        Long issueFeeMinor,
        Long replacementFeeMinor) {

    public static JourneyPolicy defaults() {
        return new JourneyPolicy(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null)
                .resolved();
    }

    public JourneyPolicy resolved() {
        return new JourneyPolicy(
                or(customerResponseSeconds, 300),
                or(partnerWaitSeconds, 900),
                or(activationWindowSeconds, 180),
                or(reminderSeconds, 60),
                or(otpConsentWindowSeconds, 90),
                or(controlsWindowSeconds, 60),
                or(firstUseWaitSeconds, 60),
                or(holdingPeriodSeconds, 20),
                or(maxDeliveryAttempts, 2),
                or(maxRemakes, 2),
                or(maxOtpAttempts, 3),
                or(renewalLeadSeconds, 30 * 24 * 3600),
                pinCarryOver == null ? Boolean.TRUE : pinCarryOver,
                issueFeeMinor == null ? 49_900L : issueFeeMinor,
                replacementFeeMinor == null ? 19_900L : replacementFeeMinor);
    }

    private static Integer or(Integer value, int fallback) {
        return value == null || value < 0 ? fallback : value;
    }
}
