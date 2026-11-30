package com.occlet.issuance.api;

import com.occlet.issuance.engine.CardSearchAttributes;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowExecutionAlreadyStarted;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import org.springframework.stereotype.Component;

/** Starts a physical journey or case with its search attributes. A reused key returns the existing one. */
@Component
class JourneyStarter {
    private final WorkflowClient client;
    private final IssuanceProperties properties;

    JourneyStarter(WorkflowClient client, IssuanceProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    /** @return true if started, false if a workflow with this ID already exists (same key reused) */
    boolean start(String workflowType, String workflowId, String tenant, String requestId, String journey, String customerRef,
            String cardId, Object input) {
        WorkflowStub stub = client.newUntypedWorkflowStub(workflowType, WorkflowOptions.newBuilder()
                .setWorkflowId(workflowId)
                .setTaskQueue(properties.taskQueue())
                .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                .setTypedSearchAttributes(CardSearchAttributes.journey(tenant, requestId, journey, customerRef, cardId))
                .build());
        try {
            stub.start(input);
            return true;
        } catch (WorkflowExecutionAlreadyStarted duplicate) {
            return false;
        }
    }
}
