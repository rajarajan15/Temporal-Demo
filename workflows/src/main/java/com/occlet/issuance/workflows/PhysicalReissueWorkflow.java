package com.occlet.issuance.workflows;

import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/**
 * Reissues a card that must not continue: lost, stolen, misused, not received, or with changed
 * details. Spec steps I1 to I15. Supersedes {@link ReissueWorkflow} for physical cards (amendment A20).
 */
@WorkflowInterface
public interface PhysicalReissueWorkflow extends PhysicalJourney {
    @WorkflowMethod(name = WorkflowTypes.PHYSICAL_REISSUE)
    WorkflowOutcome reissue(CardChangeRequest request);
}
