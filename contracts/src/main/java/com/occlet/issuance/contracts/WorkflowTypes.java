package com.occlet.issuance.contracts;

import java.util.List;

public final class WorkflowTypes {
    public static final String HELLO = "HelloWorkflow";
    public static final String VIRTUAL_CARD = "VirtualCardWorkflow";
    public static final String REISSUE = "ReissueWorkflow";
    public static final String RECONCILIATION = "ReconciliationWorkflow";
    public static final String PHYSICAL_CARD = "PhysicalCardWorkflow";
    public static final String CARD_RECOVERY = "CardRecoveryWorkflow";
    public static final String CARD_REPLACEMENT = "CardReplacementWorkflow";
    public static final String PHYSICAL_REISSUE = "PhysicalReissueWorkflow";
    public static final String CARD_RENEWAL = "CardRenewalWorkflow";
    public static final String RENEWAL_SWEEP = "RenewalSweepWorkflow";
    public static final String PROGRESS_QUERY = "progress";
    public static final String PROCESSOR_EVENT_SIGNAL = "processorEvent";
    public static final String PARTNER_EVENT_SIGNAL = "partnerEvent";
    public static final String SUPERSEDED_SIGNAL = "cardSuperseded";
    public static final String REVIEW_UPDATE = "review";
    public static final String CANCEL_UPDATE = "cancel";

    /** Every workflow type that issues a card. Reconciliation reads platform records from all of them. */
    public static final List<String> CARD_ISSUING =
            List.of(VIRTUAL_CARD, PHYSICAL_CARD, CARD_REPLACEMENT, PHYSICAL_REISSUE, CARD_RENEWAL);

    private WorkflowTypes() {}

    /** Every physical journey, issue or change, runs under this ID, as virtual issuance does (amendment A16). */
    public static String cardWorkflowId(String tenant, String requestId) {
        return "card-" + tenant + "-" + requestId;
    }

    public static String caseWorkflowId(String tenant, String caseId) {
        return "case-" + tenant + "-" + caseId;
    }

    public static String sweepWorkflowId(String tenant, String runId) {
        return "renewal-sweep-" + tenant + "-" + runId;
    }
}
