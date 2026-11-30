package com.occlet.issuance.workflows;

import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.engine.StepRunner;
import io.temporal.failure.ActivityFailure;
import io.temporal.workflow.Async;
import io.temporal.workflow.Workflow;
import java.time.Duration;

/**
 * Renewal (spec N1 to N14). The customer can decline before dispatch. The old card works until the
 * new one is activated or the old one expires, whichever comes first: a timer for the old card's
 * expiry runs alongside the journey and races activation.
 */
public class CardRenewalWorkflowImpl extends CardChangeSupport implements CardRenewalWorkflow {
    private boolean oldRetired;

    @Override
    public WorkflowOutcome renew(CardChangeRequest input) {
        begin(Journey.RENEW, JourneyPlans.renewal(), input);
        try {
            readOldCard("renewalFound");
            steps.note("renewalFound", input.sweepRunId() == null ? "OPERATOR" : "CHECK_" + input.sweepRunId());
            if (old.expiresAtMillis() != null) {
                steps.fact("oldCardExpiresAt", String.valueOf(old.expiresAtMillis()));
            }
            boolean unused = !Boolean.TRUE.equals(old.used());
            if (unused) {
                steps.fact("unusedCard", "true");
            }
            // Policy for unused cards: an unused card is not renewed without a person deciding.
            eligibility("checkEligibility", true, unused ? "UNUSED_CARD" : null);
            steps.recordDone("chooseProduct", "SAME_PRODUCT_" + old.productCode());

            // N4: the customer may say no before dispatch (India: the chance to decline is required).
            ReviewDecision offer = steps.decide(ReviewKind.RENEWAL_OFFER, "offerToDecline", null, "RENEW_SAME_PRODUCT",
                    ReviewKind.RENEWAL_OFFER.actions(), seconds(policy.customerResponseSeconds()));
            if (offer != null && offer.action() == ReviewAction.DECLINE) {
                return declined();
            }
            steps.recordDone("offerToDecline", offer == null ? "NO_ANSWER_CONTINUE" : "CONTINUE");

            confirmAddress("confirmAddress");
            charge("decideCharges", 0, true);
            steps.note("decideCharges", "WAIVED_UNDER_DISCLOSED_TERMS");

            createCard("createRenewedCard", true);
            raceOldCardExpiry();
            steps.autoRun("setControls", null, () -> {
                cardOp("setControls-security", "SECURITY_VALUES");
                writes.cardOperation(cmd("setControls-carry").with("op", "CARRY_OVER").with("oldCardId", old.cardId()));
                writes.cardOperation(cmd("setControls-pin").with("op", "GREEN_PIN_PENDING")
                        .with("carryPinFrom", policy.pinCarryOver() ? old.cardId() : null));
            });
            steps.note("setControls", "CURRENT_DEFAULTS");

            fulfilAndActivate("production", "delivery", "activation", !policy.pinCarryOver(), "followUp");

            if (!oldRetired) {
                oldRetired = true;
                String closed = steps.auto("retireOldCard", null, () -> oldCardOp("retireOldCard", "CLOSE"));
                steps.note("retireOldCard", "ACTIVATION_FIRST_OLD_" + closed);
                steps.fact("oldCardStatus", closed);
            } else {
                steps.markDone("retireOldCard");
            }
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

    /** N12, whichever comes first: a timer for the old card's expiry runs alongside the journey. */
    private void raceOldCardExpiry() {
        Long expiresAt = old.expiresAtMillis();
        if (expiresAt == null) {
            return;
        }
        Async.procedure(() -> {
            long wait = expiresAt - Workflow.currentTimeMillis();
            if (wait > 0) {
                Workflow.await(Duration.ofMillis(wait), () -> oldRetired);
            }
            if (oldRetired || steps.finished()) {
                return;
            }
            oldRetired = true;
            try {
                String status = oldCardOp("retireOldCard-expire", "EXPIRE");
                steps.recordDone("retireOldCard", "EXPIRY_FIRST_OLD_" + status);
                steps.fact("oldCardStatus", status);
            } catch (ActivityFailure notExpired) {
                steps.note("retireOldCard", "EXPIRY_NOT_APPLIED");
            }
        });
    }

    /** Declined: no new card. The old card ends at its expiry, if that falls within the renewal lead time. */
    private WorkflowOutcome declined() {
        steps.recordDone("offerToDecline", "DECLINED");
        Long expiresAt = old.expiresAtMillis();
        long wait = expiresAt == null ? -1 : expiresAt - Workflow.currentTimeMillis();
        if (wait >= 0 && wait <= policy.renewalLeadSeconds() * 1000L) {
            steps.waitFor("retireOldCard", Duration.ofMillis(Math.max(wait, 1)), () -> false, "SYSTEM");
            String status = steps.call("retireOldCard", null, () -> oldCardOp("retireOldCard-expire", "EXPIRE"));
            steps.note("retireOldCard", "OLD_CARD_" + status + "_AT_EXPIRY");
            steps.fact("oldCardStatus", status);
            return steps.end(CardStatus.EXPIRED, ErrorTypes.RENEWAL_DECLINED, RequestStatus.CANCELLED);
        }
        steps.skip("retireOldCard", "OLD_CARD_ENDS_AT_EXPIRY");
        return steps.end(CardStatus.valueOf(old.status()), ErrorTypes.RENEWAL_DECLINED, RequestStatus.CANCELLED);
    }
}
