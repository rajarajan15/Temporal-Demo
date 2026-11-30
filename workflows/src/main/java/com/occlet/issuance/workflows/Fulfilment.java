package com.occlet.issuance.workflows;

/**
 * How a created card reaches the customer. Physical cards are produced and delivered; virtual and
 * agentic cards will plug in a digital provisioning variant here (design for change, plan 3.4).
 */
interface Fulfilment {
    /** Runs until the card is with the customer, or throws a stop. */
    void fulfil();
}
