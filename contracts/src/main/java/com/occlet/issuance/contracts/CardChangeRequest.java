package com.occlet.issuance.contracts;

/**
 * Starts a replacement, reissue or renewal of an existing card. The card's own details (funding,
 * product, customer, account) are read from the processor by the workflow, not trusted from input.
 *
 * @param reason replacement: DAMAGED or FAULTY. Reissue: LOST, STOLEN, FRAUD, NOT_RECEIVED,
 *     DETAILS_CHANGED or DESTROYED. Renewal: EXPIRING
 * @param stillHeld replacement: the customer still holds the card, or it is known destroyed
 * @param originCaseId the recovery case that started this request, or null
 * @param sweepRunId the renewal check that found the card, or null
 */
public record CardChangeRequest(
        String requestId,
        String tenantId,
        Journey journey,
        String oldCardId,
        String reason,
        Boolean stillHeld,
        String addressRef,
        Boolean addressChanged,
        String deliveryMethod,
        String consentVersion,
        Long consentAtMillis,
        String channel,
        String raisedBy,
        String originCaseId,
        String sweepRunId,
        DecisionMode decisionMode,
        Integer demoPaceSeconds,
        JourneyPolicy policy) {}
