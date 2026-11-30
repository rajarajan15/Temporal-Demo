package com.occlet.issuance.contracts;

/**
 * Opens a recovery case (spec C1). Reported by the customer, or detected by the bank, for example
 * when an ATM captures the card.
 *
 * @param reportedBy CUSTOMER, a staff reference, or BANK
 */
public record RecoveryRequest(
        String caseId,
        String tenantId,
        String cardId,
        ProblemReason reason,
        String channel,
        String reportedBy,
        DecisionMode decisionMode,
        Integer demoPaceSeconds,
        JourneyPolicy policy) {}
