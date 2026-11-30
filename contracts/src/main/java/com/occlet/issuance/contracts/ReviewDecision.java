package com.occlet.issuance.contracts;

/**
 * A decision on a pending review, from an operator, the customer, or the API (OTP results).
 *
 * @param role who is deciding. Null means OPERATOR, as before physical cards
 * @param reasonCode required for a rejection on physical journeys; shown to the customer
 * @param limitMinor a credit limit, for APPROVE_LIMIT or OFFER_LOWER_LIMIT
 * @param controls comma-separated control codes, for SAVE on the controls step
 * @param note a short code, never free text. For OTP_WRONG, the attempts left
 */
public record ReviewDecision(
        ReviewAction action,
        String reviewer,
        Actor role,
        String reasonCode,
        Long limitMinor,
        String controls,
        String note) {
    public ReviewDecision(ReviewAction action, String reviewer) {
        this(action, reviewer, null, null, null, null, null);
    }

    public Actor effectiveRole() {
        return role == null ? Actor.OPERATOR : role;
    }
}
