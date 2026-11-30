package com.occlet.issuance.ports;

import java.util.Map;

/** The card bureau that makes the physical card. Events about an order arrive as webhooks. */
public interface BureauPort {
    /** ADD_TO_BATCH, SUBMIT, PACK or RECONCILE. Returns a reference or summary. */
    String operation(String idempotencyKey, String op, String cardId, Map<String, String> params);

    /** One chunk of chip and print data. */
    void printDataChunk(String idempotencyKey, String cardId, int chunk);
}
