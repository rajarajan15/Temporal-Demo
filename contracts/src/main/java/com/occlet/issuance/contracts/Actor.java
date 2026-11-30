package com.occlet.issuance.contracts;

/** Who a pending decision waits for, and who sent a decision. SYSTEM is set only by the API. */
public enum Actor {
    CUSTOMER,
    OPERATOR,
    SYSTEM
}
