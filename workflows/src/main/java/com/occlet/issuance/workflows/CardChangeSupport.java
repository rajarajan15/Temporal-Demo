package com.occlet.issuance.workflows;

import static com.occlet.issuance.workflows.JourneyPlans.RELEASE_CARD;
import static com.occlet.issuance.workflows.JourneyPlans.REVERSE_FEE;

import com.occlet.issuance.activities.api.StepCommand;
import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.CardInfo;
import com.occlet.issuance.contracts.CardRef;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.CheckResult;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.FundingType;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.engine.PlannedStep;
import com.occlet.issuance.engine.StepRunner;
import java.util.List;

/**
 * Shared steps of replacement, reissue and renewal. Each starts from an existing card, read from the
 * processor rather than trusted from input, and reuses production, delivery and activation.
 */
abstract class CardChangeSupport extends JourneySupport {
    CardChangeRequest change;
    CardInfo old;
    FundingType funding;
    private String feeStep;

    void begin(Journey journey, List<PlannedStep> plan, CardChangeRequest input) {
        change = input;
        start(journey, plan, input.tenantId(), input.requestId(), input.policy(), input.decisionMode(), input.demoPaceSeconds(),
                input.raisedBy(), null);
        steps.fact("oldCardId", input.oldCardId());
        steps.fact("reason", input.reason());
        if (input.originCaseId() != null) {
            steps.fact("originCaseId", input.originCaseId());
        }
        if (input.sweepRunId() != null) {
            steps.fact("renewalCheck", input.sweepRunId());
        }
    }

    /** Reads the old card. Its owner, account and product come from the processor. */
    CardInfo readOldCard(String step) {
        old = steps.auto(step, null, () -> reads.getCard(oldCmd(step)));
        customerRef = old.customerRef();
        funding = old.fundingType() == null ? FundingType.DEBIT : FundingType.valueOf(old.fundingType());
        steps.fact("customerRef", customerRef);
        steps.fact("fundingType", funding.name());
        steps.fact("productCode", old.productCode());
        steps.fact("oldCardStatus", old.status());
        return old;
    }

    /** A command about the old card, whatever card this journey has created. */
    StepCommand oldCmd(String step) {
        return StepCommand.of(scope, step).card(change.oldCardId());
    }

    String oldCardOp(String step, String op) {
        return writes.cardOperation(oldCmd(step).with("op", op));
    }

    /** Account in good standing and KYC current; with fraud, also no fraud signal (P4, I5, N2). */
    void eligibility(String step, boolean withFraud) {
        eligibility(step, withFraud, null);
    }

    /** As above. A non-null policy flag (for example an unused card at renewal) makes the case not clean. */
    void eligibility(String step, boolean withFraud, String policyFlag) {
        steps.setRequestStatus(RequestStatus.IN_CHECKS);
        CheckResult eligible = steps.auto(step, null, () -> writes.runCheck(cmd(step + "-eligibility").with("check", "ELIGIBILITY")
                .with("customerRef", customerRef).with("accountRef", old.accountRef())));
        String recommendation = eligible.outcome();
        boolean clean = "ELIGIBLE".equals(eligible.outcome());
        if (withFraud) {
            CheckResult fraud = steps.auto(step, null, () -> writes.runCheck(cmd(step + "-fraud").with("check", "FRAUD")
                    .with("customerRef", customerRef).with("accountRef", old.accountRef())));
            recommendation += "," + fraud.outcome();
            clean = clean && "LOW".equals(fraud.outcome());
        }
        if (policyFlag != null) {
            recommendation += "," + policyFlag;
            clean = false;
        }
        ReviewDecision decision = gate(ReviewKind.ELIGIBILITY_REVIEW, step, recommendation, clean, ReviewAction.APPROVE);
        if (decision.action() == ReviewAction.REJECT) {
            throw reject(step, decision.reasonCode());
        }
        steps.markDone(step);
        steps.setRequestStatus(RequestStatus.APPROVED);
    }

    /** A changed address is verified first; an unverified one holds the request for the customer (P5, I6, N5). */
    void confirmAddress(String step) {
        if (!Boolean.TRUE.equals(change.addressChanged())) {
            steps.recordDone(step, "SAME_ADDRESS");
            return;
        }
        CheckResult verified = steps.auto(step, null, () -> writes.runCheck(cmd(step).with("check", "ADDRESS")
                .with("addressRef", change.addressRef())));
        if ("VERIFIED".equals(verified.outcome())) {
            steps.note(step, "NEW_ADDRESS_VERIFIED");
            return;
        }
        ReviewDecision provided = steps.decide(ReviewKind.MORE_INFO, step, "ADDRESS_UNVERIFIED", "ADDRESS_PROOF",
                ReviewKind.MORE_INFO.actions(), seconds(policy.customerResponseSeconds()));
        if (provided == null) {
            throw new StepRunner.Stop(CardStatus.CANCELLED, ErrorTypes.INFO_NOT_PROVIDED, RequestStatus.EXPIRED);
        }
        steps.recordDone(step, "ADDRESS_PROOF_PROVIDED");
    }

    /** Fee or waiver by reason, undone if no card is issued (P6, I7, N6). */
    void charge(String step, long amount, boolean waive) {
        feeStep = step;
        steps.compensateWith(REVERSE_FEE, () -> undo.reverseFee(cmd(REVERSE_FEE).with("chargeStep", step)));
        long fee = steps.auto(step, null, () -> writes.chargeFee(cmd(step).with("accountRef", old.accountRef())
                .with("amountMinor", amount).with("waive", waive)));
        steps.fact("feeMinor", String.valueOf(fee));
        steps.note(step, waive ? "WAIVED" : "CHARGED");
    }

    /** The new card record, linked to the old one (P7, I8, N7). Undo: release it. */
    void createCard(String step, boolean keepNumber) {
        steps.compensateWith(RELEASE_CARD, () -> undo.releaseCard(cmd(RELEASE_CARD).with("creationStep", step)));
        CardRef card = steps.auto(step, null, () -> writes.createPhysicalCard(StepCommand.of(scope, step).with("oldCardId", old.cardId()).with("keepNumber", keepNumber)
                .with("productCode", old.productCode()).with("fundingType", funding)
                .with("customerRef", customerRef).with("accountRef", old.accountRef())));
        cardId = card.cardId();
        steps.recordCard(card);
        steps.moveTo(CardStatus.CREATED);
        steps.fact("newCardId", cardId);
        steps.note(step, keepNumber ? "SAME_NUMBER_NEW_EXPIRY" : "NEW_NUMBER");
    }

    void fulfilAndActivate(String productionStep, String deliveryStep, String activationStep, boolean pinRequired,
            String followUpStep) {
        new PhysicalFulfilment(this, change.deliveryMethod(), change.addressRef(), productionStep + "," + deliveryStep).fulfil();
        new ActivationStage(this, funding, pinRequired, followUpStep, activationStep, null).run();
    }

    void settle(String step) {
        steps.autoRun(step, null, () -> {
            cardOp(step, "LINKED_SERVICES");
            writes.settleFee(cmd(step + "-settle").with("chargeStep", feeStep));
        });
    }
}
