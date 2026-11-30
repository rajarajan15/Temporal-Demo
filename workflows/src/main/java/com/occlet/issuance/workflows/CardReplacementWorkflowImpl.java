package com.occlet.issuance.workflows;

import static com.occlet.issuance.workflows.JourneyPlans.FOLLOW_UP_ACTIVATION;

import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.ProblemReason;
import com.occlet.issuance.contracts.RecoveryRequest;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import com.occlet.issuance.engine.CardSearchAttributes;
import com.occlet.issuance.engine.StepRunner;
import io.temporal.api.enums.v1.ParentClosePolicy;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ChildWorkflowFailure;
import io.temporal.workflow.Async;
import io.temporal.workflow.ChildWorkflowOptions;
import io.temporal.workflow.Workflow;
import java.util.Set;

/**
 * Replacement (spec P1 to P14): usually the same number with a new expiry, the old card kept usable
 * until the new one is active, then retired. A card the customer no longer holds goes to recovery.
 */
public class CardReplacementWorkflowImpl extends CardChangeSupport implements CardReplacementWorkflow {
    @Override
    public WorkflowOutcome replace(CardChangeRequest input) {
        begin(Journey.REPLACE, JourneyPlans.replacement(), input);
        try {
            readOldCard("openReplacement");
            steps.note("openReplacement", input.reason());
            if (input.originCaseId() != null) {
                steps.recordDone("verifyIdentity", "VERIFIED_IN_CASE");
            } else {
                verifyByOtp("verifyIdentity");
            }
            confirmNotAtRisk();
            eligibility("checkEligibility", false);
            confirmAddress("confirmAddress");

            // The fee is waived when the bank is at fault (P6).
            boolean waive = "FAULTY".equals(input.reason()) || "DESTROYED".equals(input.reason());
            charge("consentToFee", policy.replacementFeeMinor(), waive);
            steps.note("consentToFee", (waive ? "WAIVED_" : "CHARGED_") + input.consentVersion());

            createCard("createReplacementRecord", true);
            steps.autoRun("securityAndControls", null, () -> {
                cardOp("securityAndControls-security", "SECURITY_VALUES");
                writes.cardOperation(cmd("securityAndControls-carry").with("op", "CARRY_OVER").with("oldCardId", old.cardId()));
                writes.cardOperation(cmd("securityAndControls-pin").with("op", "GREEN_PIN_PENDING")
                        .with("carryPinFrom", policy.pinCarryOver() ? old.cardId() : null));
            });
            steps.note("securityAndControls", "HSM_SIMULATED");
            boolean oldUsable = "ACTIVE".equals(old.status());
            steps.autoRun("setOldCardInterim", null, () -> oldCardOp("setOldCardInterim", "INTERIM"));
            steps.note("setOldCardInterim", oldUsable ? "OLD_CARD_STAYS_ACTIVE" : "OLD_CARD_" + old.status());

            fulfilAndActivate("production", "delivery", "activation", !policy.pinCarryOver(), FOLLOW_UP_ACTIVATION);

            String retired = steps.auto("retireOldCard", null, () -> oldCardOp("retireOldCard",
                    Set.of("ACTIVE", "TEMP_LOCKED").contains(old.status()) ? "RETIRE" : "CLOSE"));
            steps.note("retireOldCard", "OLD_CARD_" + retired);
            steps.fact("oldCardStatus", retired);
            settle("updateLinkedServicesAndClose");
            steps.note("updateLinkedServicesAndClose", "WALLETS_PAYMENTS_SIMULATED");
            return steps.end(CardStatus.ACTIVE, null, RequestStatus.COMPLETED);
        } catch (ActivityFailure failure) {
            return steps.compensateAndEnd(failure);
        } catch (StepRunner.Stop stop) {
            return endAfter(stop);
        } catch (Finish finish) {
            return endAfter(finish);
        }
    }

    /** P3: the customer still holds the card, or it is known destroyed. Otherwise it is at risk. */
    private void confirmNotAtRisk() {
        boolean destroyed = "DESTROYED".equals(change.reason());
        boolean held = Boolean.TRUE.equals(change.stillHeld()) || destroyed;
        if (!held) {
            String caseId = change.requestId() + "-rc";
            steps.run("confirmNotAtRisk", null, () -> openRecovery(caseId));
            steps.note("confirmNotAtRisk", "NOT_HELD_RECOVERY_" + caseId);
            steps.fact("nextRequestId", caseId);
            steps.fact("nextJourney", Journey.RECOVERY.name());
            throw new StepRunner.Stop(CardStatus.REQUESTED, ErrorTypes.MOVED_TO_RECOVERY, RequestStatus.CANCELLED);
        }
        boolean usable = Set.of("ACTIVE", "TEMP_LOCKED").contains(old.status());
        if (!usable && !(destroyed && "BLOCKED".equals(old.status()))) {
            throw reject("confirmNotAtRisk", ErrorTypes.INVALID_CARD_STATE);
        }
        steps.recordDone("confirmNotAtRisk", destroyed ? "KNOWN_DESTROYED" : "STILL_HELD");
    }

    /** A card that is not held is treated as lost: a recovery case blocks it first (child, abandoned on close). */
    private void openRecovery(String caseId) {
        ChildWorkflowOptions options = ChildWorkflowOptions.newBuilder()
                .setWorkflowId(WorkflowTypes.caseWorkflowId(change.tenantId(), caseId))
                .setParentClosePolicy(ParentClosePolicy.PARENT_CLOSE_POLICY_ABANDON)
                .setTypedSearchAttributes(CardSearchAttributes.journey(change.tenantId(), caseId, Journey.RECOVERY.name(),
                        customerRef, old.cardId()))
                .build();
        CardRecoveryWorkflow recovery = Workflow.newChildWorkflowStub(CardRecoveryWorkflow.class, options);
        try {
            Async.function(recovery::recover, new RecoveryRequest(caseId, change.tenantId(), old.cardId(), ProblemReason.LOST,
                    "APP", "CUSTOMER", change.decisionMode() == null ? DecisionMode.ASK : change.decisionMode(),
                    change.demoPaceSeconds(), change.policy()));
            Workflow.getWorkflowExecution(recovery).get();
        } catch (ChildWorkflowFailure alreadyStarted) {
            steps.note("confirmNotAtRisk", "RECOVERY_ALREADY_OPEN");
        }
    }
}
