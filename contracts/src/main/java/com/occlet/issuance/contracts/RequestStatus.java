package com.occlet.issuance.contracts;

/**
 * The request's own status, separate from the card's (physical card specification). DRAFT exists
 * only in the browser, so it is not listed here.
 */
public enum RequestStatus {
    RECEIVED,
    IN_CHECKS,
    PENDING_CUSTOMER,
    IN_REVIEW,
    APPROVED,
    COMPLETED,
    REJECTED,
    EXPIRED,
    CANCELLED;

    public boolean isFinal() {
        return this == COMPLETED || this == REJECTED || this == EXPIRED || this == CANCELLED;
    }
}
