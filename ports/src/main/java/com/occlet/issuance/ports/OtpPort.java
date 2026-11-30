package com.occlet.issuance.ports;

/**
 * Sends one-time passwords. Verification is done by the API, so the code never reaches a workflow
 * (amendment A18).
 */
public interface OtpPort {
    void send(String idempotencyKey);

    /** Clears a lockout after stronger verification. */
    void reset(String idempotencyKey);
}
