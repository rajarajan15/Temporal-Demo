package com.occlet.issuance.workflows;

import com.occlet.issuance.contracts.CardProgress;
import com.occlet.issuance.contracts.RenewalSweepRequest;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/**
 * "Run renewal check" (spec N1): finds cards nearing expiry and starts one renewal each. Also run by
 * a paused Temporal Schedule for regular checks.
 */
@WorkflowInterface
public interface RenewalSweepWorkflow {
    @WorkflowMethod(name = WorkflowTypes.RENEWAL_SWEEP)
    CardProgress sweep(RenewalSweepRequest request);

    @QueryMethod(name = WorkflowTypes.PROGRESS_QUERY)
    CardProgress progress();
}
