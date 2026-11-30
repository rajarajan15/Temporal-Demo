package com.occlet.issuance.contracts;

/**
 * Finds cards nearing expiry (spec N1) and starts one renewal each. Continues as new after a batch,
 * carrying the cursor and running totals.
 */
public record RenewalSweepRequest(
        String tenantId,
        String runId,
        DecisionMode decisionMode,
        Integer demoPaceSeconds,
        JourneyPolicy policy,
        String afterCardId,
        Integer foundSoFar,
        Integer startedSoFar) {}
