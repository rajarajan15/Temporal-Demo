package com.occlet.issuance.ports;

import com.occlet.issuance.contracts.CheckResult;

/** Sanctions and money-laundering screening, and fraud signals. */
public interface ScreeningPort {
    /** CLEAR or POSSIBLE_MATCH. */
    CheckResult sanctions(String idempotencyKey, String customerRef);

    /** LOW or ELEVATED, for example after a recent mobile or address change. */
    CheckResult fraud(String idempotencyKey, String customerRef, String accountRef);
}
