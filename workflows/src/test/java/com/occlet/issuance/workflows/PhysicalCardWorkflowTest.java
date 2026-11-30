package com.occlet.issuance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.occlet.issuance.contracts.Actor;
import com.occlet.issuance.contracts.CancelRequest;
import com.occlet.issuance.contracts.CardProgress;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.FundingType;
import com.occlet.issuance.contracts.PartnerEvent;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.contracts.StepState;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.client.WorkflowStub;
import io.temporal.client.WorkflowUpdateException;
import io.temporal.failure.ApplicationFailure;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Physical issuance, spec 1 to 47: happy paths, every rejection, every compensation, every failure branch. */
class PhysicalCardWorkflowTest extends JourneyTestBase {

    // ---------- happy paths ----------

    @Test
    void automaticDebitRunsEveryStepAndCompletes() {
        WorkflowStub stub = issue(debit("happy", DecisionMode.AUTOMATIC));
        fulfil(stub, true);
        WorkflowOutcome outcome = result(stub);

        assertEquals(CardStatus.ACTIVE, outcome.status());
        CardProgress p = progress(stub);
        assertEquals(RequestStatus.COMPLETED, p.requestStatus());
        for (String id : List.of("1", "2", "3", "4", "5", "6", "7", "8")) {
            assertEquals(StepState.DONE, p.steps().stream().filter(s -> id.equals(s.specId())).findFirst().orElseThrow().state(),
                    "step " + id);
        }
        assertEquals(StepState.SKIPPED, step(p, "assessCredit").state());
        assertEquals(StepState.SKIPPED, step(p, JourneyPlans.HANDLE_FAILED_DELIVERY).state());
        assertEquals("NOT_OBSERVED", step(p, "firstUse").note());
        assertEquals("CONSENT_V1@1700000000000", step(p, "takeConsent").note());
        // Every spec step has its own entry.
        assertEquals(47, p.steps().stream().filter(s -> s.specId() != null).count());
        assertEquals("ACTIVE", partners.status(p.card().cardId()));
        assertTrue(partners.called("settleFee", "closeRequest"));
        // A finished request no longer counts as open.
        assertTrue(partners.called("releaseApplication", "closeRequest-application"));
    }

    @Test
    void askModeParksAtEveryDecision() {
        WorkflowStub stub = issue(debit("ask", DecisionMode.ASK));
        decide(stub, ReviewKind.KYC_REVIEW, ReviewAction.APPROVE);
        decide(stub, ReviewKind.SANCTIONS_REVIEW, ReviewAction.CLEAR);
        decide(stub, ReviewKind.FRAUD_REVIEW, ReviewAction.CLEAR);
        decide(stub, ReviewKind.FINAL_DECISION, ReviewAction.APPROVE);
        fulfil(stub, true);
        assertEquals(CardStatus.ACTIVE, result(stub).status());
    }

    @Test
    void creditWithLowerLimitOfferAcceptedThenCancelledBeforeBureauCompensates() {
        partners.holdOn = "cardOperation:setCardAttributes/ATTRIBUTES";
        WorkflowStub stub = issue(credit("credit-offer", DecisionMode.ASK, "LOW"));
        decide(stub, ReviewKind.KYC_REVIEW, ReviewAction.APPROVE);
        decide(stub, ReviewKind.SANCTIONS_REVIEW, ReviewAction.CLEAR);
        decide(stub, ReviewKind.FRAUD_REVIEW, ReviewAction.CLEAR);
        decide(stub, ReviewKind.CREDIT_DECISION,
                new ReviewDecision(ReviewAction.OFFER_LOWER_LIMIT, "ops-2", Actor.OPERATOR, null, 150_000L, null, null));
        decide(stub, ReviewKind.LIMIT_OFFER, new ReviewDecision(ReviewAction.ACCEPT, "customer-1", Actor.CUSTOMER, null, null, null, null));
        decide(stub, ReviewKind.FINAL_DECISION, ReviewAction.APPROVE);
        await(partners.held);
        assertEquals("150000", progress(stub).facts().get("approvedLimitMinor"));

        stub.update(WorkflowTypes.CANCEL_UPDATE, Object.class, new CancelRequest("customer"));
        partners.released.countDown();
        WorkflowOutcome outcome = result(stub);

        assertEquals(CardStatus.CANCELLED, outcome.status());
        assertEquals(ErrorTypes.CANCELLED_BY_REQUEST, outcome.reasonCode());
        // Undone in reverse order: card, fee, card account, application.
        List<String> methods = partners.methods();
        List<String> undo = methods.subList(methods.indexOf("releaseCard"), methods.size());
        assertEquals(List.of("releaseCard", "reverseFee", "closeAccount", "releaseApplication"), undo);
        assertEquals(RequestStatus.CANCELLED, progress(stub).requestStatus());
    }

    @Test
    void declinedOfferEndsTheRequest() {
        partners.outcomes.put("CREDIT", "LOWER");
        WorkflowStub stub = issue(credit("offer-declined", DecisionMode.AUTOMATIC, "LOW"));
        decide(stub, ReviewKind.LIMIT_OFFER, new ReviewDecision(ReviewAction.DECLINE, "customer-1", Actor.CUSTOMER, null, null, null, null));
        WorkflowOutcome outcome = result(stub);
        assertEquals(ErrorTypes.OFFER_DECLINED, outcome.reasonCode());
        assertFalse(partners.called("createPhysicalCard", ""));
        assertTrue(partners.called("releaseApplication", ""));
    }

    @Test
    void demoPaceIsADurableTimerBeforeEachAutomaticStep() {
        partners.business.put("checkAccount", "ACCOUNT_INELIGIBLE");
        com.occlet.issuance.contracts.PhysicalCardRequest r = debit("pace", DecisionMode.AUTOMATIC);
        WorkflowStub stub = issue(new com.occlet.issuance.contracts.PhysicalCardRequest(r.requestId(), r.tenantId(), r.cardType(),
                r.fundingType(), r.productCode(), r.customerRef(), r.accountRef(), r.channel(), null, r.nameRef(), r.addressRef(),
                r.deliveryMethod(), null, null, r.disclosureVersion(), r.consentVersion(), r.consentAtMillis(), r.documentRefs(),
                r.decisionMode(), 3, POLICY));
        assertEquals("ACCOUNT_INELIGIBLE", result(stub).reasonCode());
        CardProgress p = progress(stub);
        long gap = step(p, "checkAccount").startedAtMillis() - step(p, "checkDuplicates").startedAtMillis();
        assertTrue(gap >= 3000, "gap between automatic steps was " + gap);
    }

    // ---------- rejections ----------

    @Test
    void kycRejectionNeedsAReasonAndEndsWithoutACard() {
        partners.outcomes.put("KYC", "REJECTED");
        WorkflowStub stub = issue(debit("kyc-reject", DecisionMode.ASK));
        assertEquals("REJECTED", awaitPending(stub, ReviewKind.KYC_REVIEW).recommendation());
        refused(stub, new ReviewDecision(ReviewAction.REJECT, "ops-2"), ErrorTypes.REASON_REQUIRED);
        decide(stub, ReviewKind.KYC_REVIEW, ReviewAction.REJECT);
        WorkflowOutcome outcome = result(stub);

        assertEquals(CardStatus.REJECTED, outcome.status());
        assertEquals("KYC_INCOMPLETE", outcome.reasonCode());
        CardProgress p = progress(stub);
        assertEquals(RequestStatus.REJECTED, p.requestStatus());
        assertEquals("KYC_INCOMPLETE", p.facts().get("rejectionReason"));
        assertFalse(partners.called("createPhysicalCard", ""));
        assertTrue(partners.called("notifyCustomer", "informDecision"));
    }

    @Test
    void automaticKycRejectionNeedsNobody() {
        partners.outcomes.put("KYC", "REJECTED");
        assertEquals(ErrorTypes.KYC_REJECTED, result(issue(debit("kyc-auto", DecisionMode.AUTOMATIC))).reasonCode());
    }

    @Test
    void ineligibleAccountIsRejected() {
        partners.business.put("checkAccount", "ACCOUNT_INELIGIBLE");
        WorkflowOutcome outcome = result(issue(debit("frozen", DecisionMode.AUTOMATIC)));
        assertEquals(CardStatus.REJECTED, outcome.status());
        assertEquals("ACCOUNT_INELIGIBLE", outcome.reasonCode());
    }

    @Test
    void secondOpenRequestIsRejectedAsDuplicate() {
        partners.business.put("registerApplication", "DUPLICATE_REQUEST");
        assertEquals("DUPLICATE_REQUEST", result(issue(debit("dup", DecisionMode.AUTOMATIC))).reasonCode());
    }

    @Test
    void possibleSanctionsMatchParksEvenInAutomaticModeAndCanBeRejected() {
        partners.outcomes.put("SANCTIONS", "POSSIBLE_MATCH");
        WorkflowStub stub = issue(debit("match", DecisionMode.AUTOMATIC));
        decide(stub, ReviewKind.SANCTIONS_REVIEW, ReviewAction.REJECT);
        assertEquals("SANCTIONS_MATCH", result(stub).reasonCode());
    }

    @Test
    void fraudHoldThenClearContinues() {
        partners.outcomes.put("FRAUD", "ELEVATED");
        WorkflowStub stub = issue(debit("fraud-hold", DecisionMode.AUTOMATIC));
        decide(stub, ReviewKind.FRAUD_REVIEW, ReviewAction.HOLD);
        decide(stub, ReviewKind.FRAUD_HOLD, ReviewAction.CLEAR);
        // The exception means the final decision needs a person, even in automatic mode.
        decide(stub, ReviewKind.FINAL_DECISION, ReviewAction.APPROVE);
        fulfil(stub, true);
        assertEquals(CardStatus.ACTIVE, result(stub).status());
    }

    @Test
    void creditDeclineIsRejectedWithReason() {
        WorkflowStub stub = issue(credit("credit-reject", DecisionMode.ASK, "NONE"));
        decide(stub, ReviewKind.KYC_REVIEW, ReviewAction.APPROVE);
        decide(stub, ReviewKind.SANCTIONS_REVIEW, ReviewAction.CLEAR);
        decide(stub, ReviewKind.FRAUD_REVIEW, ReviewAction.CLEAR);
        decide(stub, ReviewKind.CREDIT_DECISION, ReviewAction.REJECT);
        assertEquals("INSUFFICIENT_INCOME", result(stub).reasonCode());
    }

    @Test
    void finalDecisionRejection() {
        WorkflowStub stub = issue(request("final-reject", FundingType.DEBIT, "PHYSICAL_DEBIT_STANDARD", DecisionMode.AUTOMATIC,
                null, null, "staff-9"));
        decide(stub, ReviewKind.FINAL_DECISION, ReviewAction.REJECT);
        assertEquals("POLICY_NOT_MET", result(stub).reasonCode());
    }

    // ---------- separation of duties and roles ----------

    @Test
    void staffMemberCannotApproveTheirOwnRequestAndCustomerCannotActForOperator() {
        WorkflowStub stub = issue(request("self", FundingType.DEBIT, "PHYSICAL_DEBIT_STANDARD", DecisionMode.AUTOMATIC,
                null, null, "staff-9"));
        awaitPending(stub, ReviewKind.FINAL_DECISION);
        refused(stub, new ReviewDecision(ReviewAction.APPROVE, "STAFF-9"), ErrorTypes.SELF_APPROVAL_NOT_ALLOWED);
        refused(stub, new ReviewDecision(ReviewAction.APPROVE, "customer-1", Actor.CUSTOMER, null, null, null, null),
                ErrorTypes.ROLE_NOT_ALLOWED);
        refused(stub, new ReviewDecision(ReviewAction.START, "ops-2"), ErrorTypes.ACTION_NOT_ALLOWED);
        decide(stub, ReviewKind.FINAL_DECISION, ReviewAction.APPROVE);
        awaitStep(stub, JourneyPlans.AWAIT_BUREAU_RECEIPT, StepState.WAITING);
    }

    // ---------- pending customer ----------

    @Test
    void missingItemsWaitForTheCustomerThenContinue() {
        partners.missing = List.of("INCOME_DECLARATION");
        WorkflowStub stub = issue(debit("info", DecisionMode.AUTOMATIC));
        assertEquals("INCOME_DECLARATION", awaitPending(stub, ReviewKind.MORE_INFO).recommendation());
        assertEquals(RequestStatus.PENDING_CUSTOMER, progress(stub).requestStatus());
        decide(stub, ReviewKind.MORE_INFO, new ReviewDecision(ReviewAction.PROVIDE_INFO, "customer-1", Actor.CUSTOMER,
                null, null, null, null));
        // A request that once waited for the customer is not clean, so a person makes the final decision.
        decide(stub, ReviewKind.FINAL_DECISION, ReviewAction.APPROVE);
        awaitStep(stub, JourneyPlans.AWAIT_BUREAU_RECEIPT, StepState.WAITING);
    }

    @Test
    void missingItemsNeverProvidedExpireTheRequest() {
        partners.missing = List.of("INCOME_DECLARATION");
        WorkflowStub stub = issue(debit("expire", DecisionMode.AUTOMATIC));
        awaitPending(stub, ReviewKind.MORE_INFO);
        WorkflowOutcome outcome = result(stub);
        assertEquals(ErrorTypes.INFO_NOT_PROVIDED, outcome.reasonCode());
        assertEquals(RequestStatus.EXPIRED, progress(stub).requestStatus());
    }

    // ---------- point of no return (A2) and events ----------

    @Test
    void cancelIsRefusedOnceTheCardIsWithTheBureau() {
        WorkflowStub stub = issue(debit("ponr", DecisionMode.AUTOMATIC));
        awaitStep(stub, JourneyPlans.AWAIT_BUREAU_RECEIPT, StepState.WAITING);
        try {
            stub.update(WorkflowTypes.CANCEL_UPDATE, Object.class, new CancelRequest("too late"));
            fail("Expected CANNOT_CANCEL");
        } catch (WorkflowUpdateException e) {
            assertEquals(ErrorTypes.CANNOT_CANCEL, ((ApplicationFailure) e.getCause()).getType());
        }
    }

    @Test
    void earlyAndDuplicateEventsAreHandledOnce() {
        WorkflowStub stub = issue(debit("events", DecisionMode.AUTOMATIC));
        // Sent before the workflow even submits: kept until the wait starts.
        PartnerEvent accepted = new PartnerEvent("evt-a", "BUREAU", PartnerEvent.BUREAU_ACCEPTED, null, "submitToBureau-1", null);
        stub.signal(WorkflowTypes.PARTNER_EVENT_SIGNAL, accepted);
        stub.signal(WorkflowTypes.PARTNER_EVENT_SIGNAL, accepted);
        // An event for another order is not taken for this one.
        event(stub, PartnerEvent.CARD_PRODUCED, "submitToBureau-9");
        event(stub, PartnerEvent.CARD_PRODUCED, "submitToBureau-1");
        deliver(stub);
        activate(stub, true);
        assertEquals(CardStatus.ACTIVE, result(stub).status());
    }

    // ---------- failure column ----------

    @Test
    void bureauRejectionIsResentOnOperatorRetry() {
        WorkflowStub stub = issue(debit("bureau-reject", DecisionMode.AUTOMATIC));
        awaitStep(stub, JourneyPlans.AWAIT_BUREAU_RECEIPT, StepState.WAITING);
        event(stub, PartnerEvent.BUREAU_REJECTED, "submitToBureau-1");
        decide(stub, ReviewKind.BUREAU_REJECTED, ReviewAction.RETRY);
        produce(stub, 2);
        deliver(stub);
        activate(stub, true);
        assertEquals(CardStatus.ACTIVE, result(stub).status());
        assertTrue(partners.called("bureau", "submitToBureau-2/SUBMIT"));
    }

    @Test
    void failedQualityChecksAreRemadeThenEscalatedAndCancelledWithUndo() {
        WorkflowStub stub = issue(debit("qc", DecisionMode.AUTOMATIC));
        for (int attempt = 1; attempt <= 3; attempt++) {
            awaitStep(stub, JourneyPlans.AWAIT_BUREAU_RECEIPT, StepState.WAITING);
            awaitAttempt(stub, attempt);
            event(stub, PartnerEvent.BUREAU_ACCEPTED, "submitToBureau-" + attempt);
            event(stub, PartnerEvent.QC_FAILED, "submitToBureau-" + attempt);
        }
        // Policy allows two remakes; the third failure goes to an operator.
        decide(stub, ReviewKind.PRODUCTION_FAILING, ReviewAction.CANCEL);
        WorkflowOutcome outcome = result(stub);
        assertEquals(CardStatus.CLOSED, outcome.status());
        assertEquals(ErrorTypes.PRODUCTION_FAILED, outcome.reasonCode());
        assertEquals("3", progress(stub).facts().get("spoiledCards"));
        assertTrue(partners.called("releaseCard", ""));
        assertTrue(partners.called("reverseFee", ""));
    }

    @Test
    void failedDeliveryIsRedispatchedThenReturnedHeldAndDestroyed() {
        WorkflowStub stub = issue(debit("delivery", DecisionMode.AUTOMATIC));
        produce(stub, 1);
        awaitStep(stub, JourneyPlans.DISPATCH_CARD, StepState.WAITING);
        event(stub, PartnerEvent.DISPATCHED, "dispatchCard-1");
        event(stub, PartnerEvent.DELIVERY_FAILED, "dispatchCard-1");
        awaitStep(stub, JourneyPlans.HANDLE_FAILED_DELIVERY, StepState.WAITING);
        event(stub, PartnerEvent.DISPATCHED, "handleFailedDelivery-2");
        event(stub, PartnerEvent.DELIVERY_FAILED, "handleFailedDelivery-2");
        WorkflowOutcome outcome = result(stub);

        assertEquals(CardStatus.CLOSED, outcome.status());
        assertEquals(ErrorTypes.DELIVERY_FAILED, outcome.reasonCode());
        assertTrue(partners.called("courier", "handleFailedDelivery-destroy/DESTROY"));
        assertTrue(partners.called("cardOperation", "handleFailedDelivery-2-returned-status/STATUS"));
        assertTrue(partners.called("reverseFee", ""));
    }

    // ---------- activation ----------

    @Test
    void wrongOtpLocksUntilAnOperatorResetsIt() {
        WorkflowStub stub = issue(debit("otp", DecisionMode.AUTOMATIC));
        produce(stub, 1);
        deliver(stub);
        decide(stub, ReviewKind.ACTIVATION, ReviewAction.START);
        otpWrong(stub, 2);
        otpWrong(stub, 1);
        otpWrong(stub, 0);
        decide(stub, ReviewKind.OTP_LOCKED, ReviewAction.RETRY);
        otpVerified(stub);
        decide(stub, ReviewKind.PIN_ENTRY, ReviewAction.PIN_SET);
        decide(stub, ReviewKind.CONTROLS, new ReviewDecision(ReviewAction.SAVE, "customer-1", Actor.CUSTOMER, null, null,
                "DOMESTIC_ATM,ONLINE", null));
        event(stub, PartnerEvent.FIRST_USE_APPROVED, null);
        assertEquals(CardStatus.ACTIVE, result(stub).status());
        assertTrue(partners.called("resetOtp", ""));
        CardProgress p = progress(stub);
        assertEquals("APPROVED", step(p, "firstUse").note());
        assertEquals("DOMESTIC_ATM,ONLINE", p.facts().get("controls"));
    }

    @Test
    void debitCardNotActivatedInTimeIsBlocked() {
        WorkflowStub stub = issue(debit("not-activated", DecisionMode.AUTOMATIC));
        produce(stub, 1);
        deliver(stub);
        awaitPending(stub, ReviewKind.ACTIVATION);
        WorkflowOutcome outcome = result(stub);
        assertEquals(CardStatus.BLOCKED, outcome.status());
        assertEquals(ErrorTypes.NOT_ACTIVATED, outcome.reasonCode());
        CardProgress p = progress(stub);
        assertEquals(RequestStatus.EXPIRED, p.requestStatus());
        assertNotNull(p.facts().get("reminders"));
        assertTrue(partners.called("notifyCustomer", "followUpActivation-1"));
    }

    @Test
    void creditCardNotActivatedWithoutConsentIsClosedWithItsAccount() {
        WorkflowStub stub = issue(credit("credit-close", DecisionMode.AUTOMATIC, "HIGH"));
        produce(stub, 1);
        deliver(stub);
        awaitPending(stub, ReviewKind.ACTIVATION);
        WorkflowOutcome outcome = result(stub);
        assertEquals(CardStatus.CLOSED, outcome.status());
        assertEquals(ErrorTypes.NOT_ACTIVATED_NO_CONSENT, outcome.reasonCode());
        assertTrue(partners.called("closeAccount", "followUpActivation-close-account"));
    }

    @Test
    void creditCardConsentAfterTheDeadlineContinuesActivation() {
        WorkflowStub stub = issue(credit("credit-consent", DecisionMode.AUTOMATIC, "HIGH"));
        produce(stub, 1);
        deliver(stub);
        awaitPending(stub, ReviewKind.ACTIVATION);
        env.sleep(Duration.ofSeconds(200));
        decide(stub, ReviewKind.CREDIT_OTP_CONSENT, new ReviewDecision(ReviewAction.CONSENT, "customer-1", Actor.CUSTOMER,
                null, null, null, null));
        otpVerified(stub);
        decide(stub, ReviewKind.PIN_ENTRY, ReviewAction.PIN_SET);
        decide(stub, ReviewKind.CONTROLS, ReviewAction.SKIP);
        assertEquals(CardStatus.ACTIVE, result(stub).status());
        assertEquals("OTP_CONSENT_GIVEN", step(progress(stub), JourneyPlans.FOLLOW_UP_ACTIVATION).note());
    }

    private void awaitAttempt(WorkflowStub stub, int attempt) {
        long until = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < until) {
            Integer current = step(progress(stub), JourneyPlans.SUBMIT_TO_BUREAU).attempt();
            if (current != null && current == attempt) {
                return;
            }
            pause();
        }
        fail("Never reached attempt " + attempt);
    }

    private static void await(java.util.concurrent.CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, java.util.concurrent.TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
