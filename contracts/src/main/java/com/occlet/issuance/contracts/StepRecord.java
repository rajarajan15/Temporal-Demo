package com.occlet.issuance.contracts;

/**
 * One entry in a request's progress.
 *
 * @param specId the specification step ID, for example "12", "C4" or "P10", or null (virtual flow)
 * @param stage REQUEST, CHECKS, CREATION, PRODUCTION, DELIVERY, ACTIVATION, CASE, CHANGE, SWEEP or UNDO
 * @param parentSpecId the journey step this entry belongs to, for example "P10" for step 28 in a replacement
 * @param attempt the attempt number, when a step repeats (remake, redispatch, OTP)
 * @param waitingOn who the step waits for: CUSTOMER, OPERATOR, BUREAU, COURIER, PROCESSOR or SYSTEM
 * @param note a short code or reference. Never free text from a person
 */
public record StepRecord(
        String name,
        StepState state,
        String lastErrorCode,
        Long startedAtMillis,
        Long finishedAtMillis,
        String specId,
        String stage,
        String parentSpecId,
        Integer attempt,
        String waitingOn,
        String note) {
    public StepRecord(String name, StepState state, String lastErrorCode, Long startedAtMillis, Long finishedAtMillis) {
        this(name, state, lastErrorCode, startedAtMillis, finishedAtMillis, null, null, null, null, null, null);
    }
}
