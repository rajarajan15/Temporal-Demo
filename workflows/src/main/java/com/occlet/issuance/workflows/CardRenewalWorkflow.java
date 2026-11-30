package com.occlet.issuance.workflows;

import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** Renews one card nearing expiry: spec steps N1 to N14. */
@WorkflowInterface
public interface CardRenewalWorkflow extends PhysicalJourney {
    @WorkflowMethod(name = WorkflowTypes.CARD_RENEWAL)
    WorkflowOutcome renew(CardChangeRequest request);
}
