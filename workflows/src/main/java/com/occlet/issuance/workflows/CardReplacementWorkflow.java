package com.occlet.issuance.workflows;

import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** Replaces a damaged or faulty card that is not at risk: spec steps P1 to P14. */
@WorkflowInterface
public interface CardReplacementWorkflow extends PhysicalJourney {
    @WorkflowMethod(name = WorkflowTypes.CARD_REPLACEMENT)
    WorkflowOutcome replace(CardChangeRequest request);
}
