package com.occlet.issuance.workflows;

import com.occlet.issuance.contracts.PhysicalCardRequest;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** New physical debit or credit card issuance: spec steps 1 to 47. */
@WorkflowInterface
public interface PhysicalCardWorkflow extends PhysicalJourney {
    @WorkflowMethod(name = WorkflowTypes.PHYSICAL_CARD)
    WorkflowOutcome issue(PhysicalCardRequest request);
}
