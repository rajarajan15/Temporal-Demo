package com.occlet.issuance.ports;

import com.occlet.issuance.contracts.CheckResult;

public interface CreditPort {
    /** APPROVE (with the limit), LOWER (with a lower limit) or DECLINE. */
    CheckResult assess(String idempotencyKey, String customerRef, String incomeBand, long requestedLimitMinor);
}
