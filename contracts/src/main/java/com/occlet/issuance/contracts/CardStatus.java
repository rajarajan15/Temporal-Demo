package com.occlet.issuance.contracts;

/**
 * Card states. Design section 5, plus DELIVERED from amendment A6, plus the physical card states
 * from the physical card specification (amendment A15). New values are only ever appended.
 */
public enum CardStatus {
    REQUESTED,
    KYC_PASSED,
    /** The spec's "Inactive": created, not usable. */
    CREATED,
    ACTIVE,
    PERSONALIZED,
    IN_PRODUCTION,
    /** The spec's "Dispatched". */
    SHIPPED,
    DELIVERED,
    REJECTED,
    CANCELLED,
    UNDER_REVIEW,
    /** Permanently blocked (hotlisted). Never unblocked. */
    BLOCKED,
    TEMP_LOCKED,
    REPLACED,
    EXPIRED,
    CLOSED,
    PRODUCED,
    PRODUCTION_FAILED,
    RETURNED
}
