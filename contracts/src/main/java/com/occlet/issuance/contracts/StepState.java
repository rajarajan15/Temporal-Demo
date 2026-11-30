package com.occlet.issuance.contracts;

public enum StepState {
    PENDING,
    RUNNING,
    /** Waiting for a signal or a timer. */
    WAITING,
    /** Waiting for an operator or customer decision. */
    PARKED,
    DONE,
    FAILED,
    COMPENSATING,
    COMPENSATED,
    /** Not applicable to this request, for example credit assessment on a debit card. */
    SKIPPED
}
