package com.occlet.issuance.workflows;

import static com.occlet.issuance.workflows.JourneyPlans.CLOSE_CARD_ACCOUNT;
import static com.occlet.issuance.workflows.JourneyPlans.FOLLOW_UP_ACTIVATION;
import static com.occlet.issuance.workflows.JourneyPlans.RELEASE_APPLICATION;
import static com.occlet.issuance.workflows.JourneyPlans.RELEASE_CARD;
import static com.occlet.issuance.workflows.JourneyPlans.REVERSE_FEE;

import com.occlet.issuance.contracts.CardRef;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.CheckResult;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.FundingType;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.PartnerEvent;
import com.occlet.issuance.contracts.PhysicalCardRequest;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.engine.StepRunner;
import io.temporal.failure.ActivityFailure;
import java.util.List;
import java.util.Set;

/**
 * Issues a new physical card, from the submitted request to the closed request (spec 1 to 47).
 * Steps 1 to 8 happen in the wizard and are recorded from the submitted data.
 */
public class PhysicalCardWorkflowImpl extends JourneySupport implements PhysicalCardWorkflow {
    private PhysicalCardRequest request;
    private boolean credit;
    private boolean exceptionSeen;

    @Override
    public WorkflowOutcome issue(PhysicalCardRequest input) {
        request = input;
        credit = input.fundingType() == FundingType.CREDIT;
        start(Journey.ISSUE, JourneyPlans.issue(), input.tenantId(), input.requestId(), input.policy(), input.decisionMode(),
                input.demoPaceSeconds(), input.raisedBy(), input.customerRef());
        steps.fact("fundingType", String.valueOf(input.fundingType()));
        steps.fact("productCode", input.productCode());
        steps.fact("customerRef", input.customerRef());
        if (input.requestedLimitMinor() != null) {
            steps.fact("requestedLimitMinor", String.valueOf(input.requestedLimitMinor()));
        }
        try {
            recordRequest();
            checksAndDecision();
            createCard();
            new PhysicalFulfilment(this, input.deliveryMethod(), input.addressRef(), null).fulfil();
            new ActivationStage(this, input.fundingType(), true, FOLLOW_UP_ACTIVATION, null, "setUpAccountLink").run();
            firstUse();
            steps.autoRun("closeRequest", null, () -> {
                writes.settleFee(cmd("closeRequest").with("chargeStep", "decideCharges"));
                // The request is no longer open, so it stops counting as a duplicate (step 10).
                writes.releaseApplication(cmd("closeRequest-application").with("registrationStep", "checkDuplicates"));
            });
            steps.note("closeRequest", "RETENTION_SET");
            return steps.end(CardStatus.ACTIVE, null, RequestStatus.COMPLETED);
        } catch (ActivityFailure failure) {
            return steps.compensateAndEnd(failure);
        } catch (StepRunner.Stop stop) {
            if (activated) {
                releaseApplicationSlot();
            }
            return endAfter(stop);
        } catch (Finish finish) {
            releaseApplicationSlot();
            return endAfter(finish);
        }
    }

    /** Endings without compensation still free the application slot. A failure here never changes the outcome. */
    private void releaseApplicationSlot() {
        try {
            undo.releaseApplication(cmd(RELEASE_APPLICATION).with("registrationStep", "checkDuplicates"));
        } catch (ActivityFailure slotKept) {
            steps.fact("applicationSlot", "NOT_RELEASED");
        }
    }

    /** Steps 1 to 8: done in the wizard, recorded from what was submitted. */
    private void recordRequest() {
        PhysicalCardRequest r = request;
        steps.recordDone("requestReceived", "CHANNEL_" + (r.channel() == null ? "APP" : r.channel()));
        steps.recordDone("identifyCustomer", "EXISTING_CUSTOMER");
        steps.recordDone("chooseCard", r.productCode());
        steps.recordDone("discloseTerms", r.disclosureVersion() == null ? "NONE" : r.disclosureVersion());
        steps.recordDone("captureDetails", r.deliveryMethod() == null ? "COURIER" : r.deliveryMethod());
        // Consent is explicit and never assumed: its version and time are kept (spec 6).
        steps.recordDone("takeConsent", r.consentVersion() + "@" + r.consentAtMillis());
        steps.recordDone("collectDocuments",
                r.documentRefs() == null || r.documentRefs().isEmpty() ? "NONE" : "DOCUMENTS_" + r.documentRefs().size());
        steps.recordDone("acknowledgeRequest", r.requestId());
    }

    /** Steps 9 to 17. */
    private void checksAndDecision() {
        PhysicalCardRequest r = request;
        steps.setRequestStatus(RequestStatus.IN_CHECKS);

        List<String> missing = steps.auto("checkCompleteness", null, () -> reads.checkCompleteness(r));
        if (!missing.isEmpty()) {
            askForInformation("checkCompleteness", String.join(",", missing));
        }

        steps.compensateWith(RELEASE_APPLICATION, () -> undo.releaseApplication(cmd(RELEASE_APPLICATION)
                .with("registrationStep", "checkDuplicates")));
        steps.autoRun("checkDuplicates", null, () -> writes.registerApplication(cmd("checkDuplicates")
                .with("customerRef", customerRef).with("accountRef", r.accountRef()).with("productCode", r.productCode())));

        if (credit) {
            steps.skip("checkAccount", "CREDIT_CARD_ACCOUNT");
        } else {
            steps.autoRun("checkAccount", null, () -> writes.checkAccount(cmd("checkAccount")
                    .with("accountRef", r.accountRef()).with("fundingType", "DEBIT")));
        }

        CheckResult kyc = check("checkKyc", "KYC");
        if ("REJECTED".equals(kyc.outcome()) && mode == com.occlet.issuance.contracts.DecisionMode.AUTOMATIC) {
            throw reject("checkKyc", ErrorTypes.KYC_REJECTED);
        }
        decided("checkKyc", gate(ReviewKind.KYC_REVIEW, "checkKyc", kyc.outcome(), "APPROVED".equals(kyc.outcome()),
                ReviewAction.APPROVE), !"APPROVED".equals(kyc.outcome()));

        CheckResult sanctions = check("screenSanctions", "SANCTIONS");
        decided("screenSanctions", gate(ReviewKind.SANCTIONS_REVIEW, "screenSanctions", sanctions.outcome(),
                "CLEAR".equals(sanctions.outcome()), ReviewAction.CLEAR), !"CLEAR".equals(sanctions.outcome()));

        CheckResult fraud = check("checkFraud", "FRAUD");
        ReviewDecision fraudDecision = gate(ReviewKind.FRAUD_REVIEW, "checkFraud", fraud.outcome(),
                "LOW".equals(fraud.outcome()), ReviewAction.CLEAR);
        while (fraudDecision.action() == ReviewAction.HOLD) {
            exceptionSeen = true;
            steps.note("checkFraud", "HELD");
            fraudDecision = steps.decide(ReviewKind.FRAUD_HOLD, "checkFraud", null, "ON_HOLD",
                    ReviewKind.FRAUD_HOLD.actions(), null);
        }
        decided("checkFraud", fraudDecision, !"LOW".equals(fraud.outcome()));

        if (credit) {
            assessCredit();
        } else {
            steps.skip("assessCredit", "DEBIT_NOT_APPLICABLE");
        }

        // Spec 16: in AUTOMATIC mode a clean, self-service request needs no person; a staff-assisted or
        // exceptional one does, and its raiser may not approve it (validator).
        boolean clean = !exceptionSeen && r.raisedBy() == null;
        while (true) {
            ReviewDecision decision = gate(ReviewKind.FINAL_DECISION, "manualReview", clean ? "CLEAN" : "EXCEPTIONS",
                    clean, ReviewAction.APPROVE);
            if (decision.action() == ReviewAction.REQUEST_INFO) {
                askForInformation("manualReview", "MORE_INFORMATION");
                continue;
            }
            decided("manualReview", decision, false);
            break;
        }
        steps.setRequestStatus(RequestStatus.APPROVED);
        steps.autoRun("informDecision", null, () -> bestEffort.notifyCustomer(cmd("informDecision")
                .with("template", "REQUEST_APPROVED").with("customerRef", customerRef)));
        steps.note("informDecision", "APPROVED");
    }

    /** Step 15: credit report, income and repayment capacity set the limit. */
    private void assessCredit() {
        PhysicalCardRequest r = request;
        CheckResult assessment = steps.auto("assessCredit", null, () -> writes.runCheck(cmd("assessCredit")
                .with("check", "CREDIT").with("customerRef", customerRef).with("incomeBand", r.incomeBand())
                .with("requestedLimitMinor", r.requestedLimitMinor())));
        String outcome = assessment.outcome();
        long requested = r.requestedLimitMinor() == null ? 0 : r.requestedLimitMinor();
        Long offered = null;
        long limit = requested;
        boolean automatic = mode == com.occlet.issuance.contracts.DecisionMode.AUTOMATIC;
        if (automatic && "DECLINE".equals(outcome)) {
            throw reject("assessCredit", "INSUFFICIENT_INCOME");
        }
        if (automatic && "LOWER".equals(outcome)) {
            offered = assessment.limitMinor();
            steps.note("assessCredit", "AUTO_LOWER_OFFER");
        } else {
            ReviewDecision decision = gate(ReviewKind.CREDIT_DECISION, "assessCredit",
                    outcome + ":" + assessment.limitMinor(), "APPROVE".equals(outcome), ReviewAction.APPROVE_LIMIT);
            switch (decision.action()) {
                case REJECT -> throw reject("assessCredit", decision.reasonCode());
                case OFFER_LOWER_LIMIT -> offered = decision.limitMinor();
                default -> limit = decision.limitMinor() != null ? decision.limitMinor()
                        : assessment.limitMinor() != null && assessment.limitMinor() > 0 ? assessment.limitMinor() : requested;
            }
        }
        if (offered != null) {
            exceptionSeen = true;
            steps.fact("offeredLimitMinor", String.valueOf(offered));
            ReviewDecision answer = steps.decide(ReviewKind.LIMIT_OFFER, "assessCredit", null, "OFFER:" + offered,
                    ReviewKind.LIMIT_OFFER.actions(), seconds(policy.customerResponseSeconds()));
            if (answer == null) {
                notifyCustomer("informDecision", "OFFER_EXPIRED");
                throw new StepRunner.Stop(CardStatus.CANCELLED, ErrorTypes.OFFER_NOT_ANSWERED, RequestStatus.EXPIRED);
            }
            if (answer.action() == ReviewAction.DECLINE) {
                notifyCustomer("informDecision", "OFFER_DECLINED");
                throw new StepRunner.Stop(CardStatus.CANCELLED, ErrorTypes.OFFER_DECLINED, RequestStatus.CANCELLED);
            }
            limit = offered;
            steps.note("assessCredit", "LOWER_LIMIT_ACCEPTED");
        }
        steps.fact("approvedLimitMinor", String.valueOf(limit));
        steps.markDone("assessCredit");
    }

    /** Steps 18 to 25. Each undo is registered before its call (A3). */
    private void createCard() {
        PhysicalCardRequest r = request;
        long limit = credit && steps.fact("approvedLimitMinor") != null ? Long.parseLong(steps.fact("approvedLimitMinor")) : 0;

        steps.compensateWith(CLOSE_CARD_ACCOUNT, () -> undo.closeAccount(cmd(CLOSE_CARD_ACCOUNT).with("setupStep", "setUpAccountLink")));
        String account = steps.auto("setUpAccountLink", null, () -> writes.setUpAccount(cmd("setUpAccountLink")
                .with("customerRef", customerRef).with("accountRef", r.accountRef())
                .with("fundingType", r.fundingType()).with("limitMinor", limit)));
        steps.fact("cardAccountRef", account);
        steps.note("setUpAccountLink", credit ? "CARD_ACCOUNT_AND_BILLING_CYCLE" : "LINKED_TO_ACCOUNT");

        steps.compensateWith(REVERSE_FEE, () -> undo.reverseFee(cmd(REVERSE_FEE).with("chargeStep", "decideCharges")));
        long fee = steps.auto("decideCharges", null, () -> writes.chargeFee(cmd("decideCharges")
                .with("accountRef", r.accountRef()).with("amountMinor", policy.issueFeeMinor())));
        steps.fact("feeMinor", String.valueOf(fee));

        steps.compensateWith(RELEASE_CARD, () -> undo.releaseCard(cmd(RELEASE_CARD).with("creationStep", "reserveCardNumber")));
        CardRef card = steps.auto("reserveCardNumber", null, () -> writes.createPhysicalCard(cmd("reserveCardNumber")
                .with("fundingType", r.fundingType()).with("productCode", r.productCode())
                .with("customerRef", customerRef).with("accountRef", r.accountRef())));
        cardId = card.cardId();
        steps.recordCard(card);
        steps.moveTo(CardStatus.CREATED);

        steps.autoRun("setCardAttributes", null, () -> cardOp("setCardAttributes", "ATTRIBUTES"));
        steps.autoRun("createSecurityValues", null, () -> cardOp("createSecurityValues", "SECURITY_VALUES"));
        steps.note("createSecurityValues", "HSM_SIMULATED");
        steps.autoRun("createCardRecord", null, () -> cardOp("createCardRecord", "CREATE_RECORD"));
        steps.note("createCardRecord", "INACTIVE");
        steps.autoRun("setDefaultControls", null, () -> cardOp("setDefaultControls", "DEFAULT_CONTROLS"));
        steps.note("setDefaultControls", "DOMESTIC_ATM,DOMESTIC_POS");
        steps.autoRun("setUpGreenPin", null, () -> cardOp("setUpGreenPin", "GREEN_PIN_PENDING"));
        steps.note("setUpGreenPin", "PIN_PENDING");
    }

    /** Step 46: the first purchase, if it happens within the wait (simulated authorisation). */
    private void firstUse() {
        PartnerEvent use = awaitCardEvent("firstUse", Set.of(PartnerEvent.FIRST_USE_APPROVED, PartnerEvent.FIRST_USE_DECLINED),
                seconds(policy.firstUseWaitSeconds()));
        if (use == null) {
            steps.recordDone("firstUse", "NOT_OBSERVED");
        } else if (PartnerEvent.FIRST_USE_APPROVED.equals(use.type())) {
            steps.recordDone("firstUse", "APPROVED");
        } else {
            steps.recordDone("firstUse", "DECLINED_" + use.detail());
        }
    }

    private CheckResult check(String step, String kind) {
        return steps.auto(step, null, () -> writes.runCheck(cmd(step).with("check", kind)
                .with("customerRef", customerRef).with("accountRef", request.accountRef())));
    }

    private void decided(String step, ReviewDecision decision, boolean exception) {
        if (exception) {
            exceptionSeen = true;
        }
        if (decision.action() == ReviewAction.REJECT) {
            throw reject(step, decision.reasonCode());
        }
        steps.markDone(step);
    }

    /** Pending customer: the request waits for the missing items, and expires if they never come. */
    private void askForInformation(String step, String items) {
        exceptionSeen = true;
        steps.fact("missingItems", items);
        ReviewDecision provided = steps.decide(ReviewKind.MORE_INFO, step, ErrorTypes.MISSING_ITEMS, items,
                ReviewKind.MORE_INFO.actions(), seconds(policy.customerResponseSeconds()));
        if (provided == null) {
            notifyCustomer("informDecision", "REQUEST_EXPIRED");
            throw new StepRunner.Stop(CardStatus.CANCELLED, ErrorTypes.INFO_NOT_PROVIDED, RequestStatus.EXPIRED);
        }
        steps.fact("missingItems", null);
        steps.note(step, "INFO_PROVIDED");
        steps.markDone(step);
        steps.setRequestStatus(RequestStatus.IN_CHECKS);
    }
}
