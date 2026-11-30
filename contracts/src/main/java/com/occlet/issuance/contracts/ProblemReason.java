package com.occlet.issuance.contracts;

/** Why a recovery case was opened (spec C3), plus a customer's request to close the card. */
public enum ProblemReason {
    MISPLACED,
    LOST,
    STOLEN,
    FRAUD,
    FORGOT_PIN,
    PIN_ATTEMPTS_EXCEEDED,
    CAPTURED_BY_ATM,
    DAMAGED,
    NOT_RECEIVED,
    CLOSE_REQUESTED;

    /** At risk of misuse: blocked permanently at once, and a new card gets a new number. */
    public boolean atRisk() {
        return this == LOST || this == STOLEN || this == FRAUD || this == NOT_RECEIVED;
    }
}
