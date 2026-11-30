package com.occlet.issuance.workflows;

import static com.occlet.issuance.workflows.JourneyPlans.FOLLOW_UP_ACTIVATION;

import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.engine.StepRunner;
import io.temporal.failure.ActivityFailure;
import java.util.Set;

/**
 * Reissue (spec I1 to I15). An at-risk card is permanently blocked before anything else and the new
 * card gets a new number and a new PIN. A details change keeps the number, by policy.
 */
public class PhysicalReissueWorkflowImpl extends CardChangeSupport implements PhysicalReissueWorkflow {
    static final Set<String> AT_RISK = Set.of("LOST", "STOLEN", "FRAUD", "NOT_RECEIVED");
    private static final Set<String> WAIVED = Set.of("STOLEN", "FRAUD", "NOT_RECEIVED", "DESTROYED");

    @Override
    public WorkflowOutcome reissue(CardChangeRequest input) {
        begin(Journey.REISSUE, JourneyPlans.reissue(), input);
        boolean atRisk = AT_RISK.contains(input.reason());
        try {
            readOldCard("openReissue");
            steps.note("openReissue", input.originCaseId() != null ? "FROM_CASE_" + input.originCaseId()
                    : "DETAILS_CHANGED".equals(input.reason()) ? "CHANGE_REQUEST" : "BANK_DECISION");
            if (input.originCaseId() != null) {
                steps.recordDone("verifyIdentity", "VERIFIED_IN_CASE");
            } else {
                verifyByOtp("verifyIdentity");
            }

            // I3: an at-risk card is already permanently blocked; if not, block it first.
            if (atRisk && !Set.of("BLOCKED", "CLOSED").contains(old.status())) {
                String status = steps.auto("confirmOldCardState", null, () -> oldCardOp("confirmOldCardState", "HOTLIST"));
                steps.note("confirmOldCardState", "BLOCKED_FIRST_" + status);
            } else {
                steps.recordDone("confirmOldCardState", atRisk ? "ALREADY_BLOCKED" : "NOT_AT_RISK_" + old.status());
            }
            if (input.consentVersion() == null) {
                throw new StepRunner.Stop(CardStatus.REQUESTED, ErrorTypes.MISSING_ITEMS, RequestStatus.CANCELLED);
            }
            // India: explicit consent is needed to replace a card blocked at the cardholder's request.
            steps.recordDone("takeConsent", input.consentVersion() + "@" + input.consentAtMillis());

            eligibility("checkEligibilityAndFraud", true);
            confirmAddress("confirmDetails");
            charge("decideCharges", policy.replacementFeeMinor(), WAIVED.contains(input.reason()));

            createCard("createNewCard", !atRisk);
            steps.autoRun("linkAndCarryOver", null, () -> writes.cardOperation(cmd("linkAndCarryOver")
                    .with("op", "CARRY_OVER").with("oldCardId", old.cardId())));
            steps.note("linkAndCarryOver", "SAME_ACCOUNT_LIMITS_ADDONS_NOT_APPLICABLE");
            boolean pinRequired = atRisk || !policy.pinCarryOver();
            steps.autoRun("setControls", null, () -> {
                cardOp("setControls", "DEFAULT_CONTROLS");
                cardOp("setControls-security", "SECURITY_VALUES");
                writes.cardOperation(cmd("setControls-pin").with("op", "GREEN_PIN_PENDING")
                        .with("carryPinFrom", pinRequired ? null : old.cardId()));
            });
            steps.note("setControls", "SAFE_DEFAULTS");

            fulfilAndActivate("production", "delivery", "activation", pinRequired, FOLLOW_UP_ACTIVATION);

            String closed = steps.auto("closeOldCard", null, () -> oldCardOp("closeOldCard", "CLOSE"));
            steps.note("closeOldCard", "OLD_CARD_" + closed + "_NETWORK_WALLETS_UPDATER_SIMULATED");
            steps.fact("oldCardStatus", closed);
            settle("closeRequest");
            steps.note("closeRequest", input.originCaseId() != null ? "LINKED_TO_" + input.originCaseId() : "RECORDS_COMPLETE");
            return steps.end(CardStatus.ACTIVE, null, RequestStatus.COMPLETED);
        } catch (ActivityFailure failure) {
            return steps.compensateAndEnd(failure);
        } catch (StepRunner.Stop stop) {
            return endAfter(stop);
        } catch (Finish finish) {
            return endAfter(finish);
        }
    }
}
