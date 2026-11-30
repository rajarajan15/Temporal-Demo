package com.occlet.issuance.workflows;

import com.occlet.issuance.contracts.RecoveryRequest;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** A recovery case for an existing card: spec steps C1 to C12. */
@WorkflowInterface
public interface CardRecoveryWorkflow extends PhysicalJourney {
    @WorkflowMethod(name = WorkflowTypes.CARD_RECOVERY)
    WorkflowOutcome recover(RecoveryRequest request);
}
