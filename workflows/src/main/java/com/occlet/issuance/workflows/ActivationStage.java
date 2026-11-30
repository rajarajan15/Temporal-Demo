package com.occlet.issuance.workflows;

import static com.occlet.issuance.workflows.JourneyPlans.ACTIVATE_CARD;
import static com.occlet.issuance.workflows.JourneyPlans.OFFER_CONTROLS;
import static com.occlet.issuance.workflows.JourneyPlans.SET_PIN;
import static com.occlet.issuance.workflows.JourneyPlans.START_ACTIVATION;
import static com.occlet.issuance.workflows.JourneyPlans.SYNC_NETWORK;
import static com.occlet.issuance.workflows.JourneyPlans.VERIFY_CUSTOMER;

import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.FundingType;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.engine.StepRunner;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.List;

/**
 * Activation (spec 39 to 44) with the non-activation follow-up (45), shared by every journey.
 *
 * <p>The activation window is a timer raced against the customer: reminders go out while it runs.
 * At the deadline a debit card is blocked (A6). A credit card asks for the customer's OTP consent;
 * without it the card and its account are closed.
 */
final class ActivationStage {
    private final JourneySupport j;
    private final FundingType funding;
    private final boolean pinRequired;
    private final String followUpStep;
    private final String parentStep;
    private final String accountSetupStep;

    /**
     * @param pinRequired false when the card number and PIN carry over (replacement, renewal)
     * @param followUpStep 45 in issuance, N13 in renewal
     * @param accountSetupStep the step that opened a credit card account, closed if consent is refused
     */
    ActivationStage(JourneySupport journey, FundingType funding, boolean pinRequired, String followUpStep, String parentStep,
            String accountSetupStep) {
        this.j = journey;
        this.funding = funding;
        this.pinRequired = pinRequired;
        this.followUpStep = followUpStep;
        this.parentStep = parentStep;
        this.accountSetupStep = accountSetupStep;
    }

    void run() {
        StepRunner steps = j.steps;
        if (parentStep != null) {
            steps.running(parentStep);
        }
        waitForStart();

        j.verifyByOtp(VERIFY_CUSTOMER);

        if (pinRequired) {
            // The PIN is checked and discarded in the browser; only "PIN set" arrives (simulated green PIN).
            steps.decide(ReviewKind.PIN_ENTRY, SET_PIN, null, "GREEN_PIN", List.of(ReviewAction.PIN_SET), null);
            steps.run(SET_PIN, null, () -> j.cardOp(SET_PIN, "PIN_SET"));
            steps.note(SET_PIN, "GREEN_PIN_SET");
        } else {
            steps.skip(SET_PIN, "PIN_CARRIED_OVER");
        }

        steps.autoRun(ACTIVATE_CARD, CardStatus.ACTIVE, () -> j.cardOp(ACTIVATE_CARD, "ACTIVATE"));
        j.activated = true;
        steps.autoRun(SYNC_NETWORK, null, () -> j.cardOp(SYNC_NETWORK, "NETWORK_SYNC"));
        steps.note(SYNC_NETWORK, "SWITCH_NETWORK_WALLETS");
        steps.markDone(followUpStep);
        if (steps.fact("reminders") == null) {
            steps.note(followUpStep, "ACTIVATED_IN_TIME");
        }

        ReviewDecision controls = steps.decide(ReviewKind.CONTROLS, OFFER_CONTROLS, null, "DOMESTIC_ATM,DOMESTIC_POS",
                ReviewKind.CONTROLS.actions(), j.seconds(j.policy.controlsWindowSeconds()));
        if (controls != null && controls.action() == ReviewAction.SAVE) {
            steps.run(OFFER_CONTROLS, null, () -> j.writes.cardOperation(j.cmd(OFFER_CONTROLS)
                    .with("op", "SAVE_CONTROLS").with("controls", controls.controls())));
            steps.note(OFFER_CONTROLS, "SAVED");
            steps.fact("controls", controls.controls());
        } else {
            steps.recordDone(OFFER_CONTROLS, "DEFAULTS_KEPT");
        }
        j.notifyCustomer(OFFER_CONTROLS, "CARD_ACTIVE");
        if (parentStep != null) {
            steps.markDone(parentStep);
        }
    }

    /** Step 39 raced against the activation window, with reminders (spec 45). */
    private void waitForStart() {
        StepRunner steps = j.steps;
        long deadline = Workflow.currentTimeMillis() + j.policy.activationWindowSeconds() * 1000L;
        steps.watching(followUpStep, "CUSTOMER");
        steps.fact("activationDeadline", String.valueOf(deadline));
        int reminders = 0;
        while (true) {
            long remaining = deadline - Workflow.currentTimeMillis();
            if (remaining <= 0) {
                if (nonActivation()) {
                    break;
                }
            }
            Duration wait = Duration.ofMillis(Math.min(Math.max(remaining, 1000), j.policy.reminderSeconds() * 1000L));
            ReviewDecision started = steps.decide(ReviewKind.ACTIVATION, START_ACTIVATION, null, "APP",
                    List.of(ReviewAction.START), wait);
            if (started != null) {
                break;
            }
            if (Workflow.currentTimeMillis() < deadline) {
                reminders++;
                steps.fact("reminders", String.valueOf(reminders));
                steps.note(followUpStep, "REMINDERS_" + reminders);
                j.notifyCustomer(followUpStep + "-" + reminders, "ACTIVATION_REMINDER");
            }
        }
        steps.fact("activationDeadline", null);
        steps.recordDone(START_ACTIVATION, "APP");
    }

    /**
     * The deadline passed. Returns true if a credit customer consented with an OTP, so activation goes
     * on; otherwise ends the journey.
     */
    private boolean nonActivation() {
        StepRunner steps = j.steps;
        if (funding == FundingType.CREDIT) {
            ReviewDecision consent = steps.decide(ReviewKind.CREDIT_OTP_CONSENT, followUpStep, ErrorTypes.NOT_ACTIVATED,
                    "OTP_CONSENT_NEEDED", ReviewKind.CREDIT_OTP_CONSENT.actions(), j.seconds(j.policy.otpConsentWindowSeconds()));
            if (consent != null && consent.action() == ReviewAction.CONSENT) {
                steps.note(followUpStep, "OTP_CONSENT_GIVEN");
                steps.watching(followUpStep, "CUSTOMER");
                return true;
            }
            steps.run(followUpStep, null, () -> {
                j.cardOp(followUpStep + "-close", "CLOSE");
                if (accountSetupStep != null) {
                    j.writes.closeAccount(j.cmd(followUpStep + "-close-account").with("setupStep", accountSetupStep));
                }
            });
            steps.note(followUpStep, "CLOSED_NO_CONSENT");
            j.notifyCustomer(followUpStep, "CARD_CLOSED_NOT_ACTIVATED");
            throw new JourneySupport.Finish(CardStatus.CLOSED, ErrorTypes.NOT_ACTIVATED_NO_CONSENT, RequestStatus.EXPIRED);
        }
        steps.run(followUpStep, null, () -> j.cardOp(followUpStep + "-block", "HOTLIST"));
        steps.note(followUpStep, "BLOCKED_NOT_ACTIVATED");
        j.notifyCustomer(followUpStep, "CARD_BLOCKED_NOT_ACTIVATED");
        throw new JourneySupport.Finish(CardStatus.BLOCKED, ErrorTypes.NOT_ACTIVATED, RequestStatus.EXPIRED);
    }
}
