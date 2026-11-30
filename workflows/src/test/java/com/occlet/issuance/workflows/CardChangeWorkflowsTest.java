package com.occlet.issuance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.occlet.issuance.contracts.Actor;
import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.CardProgress;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.JourneyPolicy;
import com.occlet.issuance.contracts.RenewalSweepRequest;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.contracts.StepState;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import org.junit.jupiter.api.Test;

/** Replacement (P1-P14), reissue (I1-I15), renewal (N1-N14) and the renewal check. */
class CardChangeWorkflowsTest extends JourneyTestBase {

    // ---------- replacement ----------

    @Test
    void replacementKeepsTheNumberAndPinAndRetiresTheOldCardOnActivation() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = change(WorkflowTypes.CARD_REPLACEMENT, Journey.REPLACE,
                changeRequest("rpl", Journey.REPLACE, "card_OLD", "DAMAGED", DecisionMode.AUTOMATIC));
        otpVerified(stub);
        produce(stub, 1);
        // The old card stays usable while the new one is made.
        assertEquals("ACTIVE", partners.status("card_OLD"));
        deliver(stub);
        activate(stub, false);
        WorkflowOutcome outcome = result(stub);

        assertEquals(CardStatus.ACTIVE, outcome.status());
        assertEquals("REPLACED", partners.status("card_OLD"));
        CardProgress p = progress(stub);
        assertEquals(StepState.SKIPPED, step(p, JourneyPlans.SET_PIN).state());
        assertEquals("SAME_NUMBER_NEW_EXPIRY", step(p, "createReplacementRecord").note());
        assertEquals("P10", step(p, JourneyPlans.SUBMIT_TO_BUREAU).parentSpecId());
        assertEquals(StepState.DONE, step(p, "production").state());
        assertEquals("19900", p.facts().get("feeMinor"));
    }

    @Test
    void cardNoLongerHeldMovesToRecovery() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        CardChangeRequest request = changeRequest("rpl-lost", Journey.REPLACE, "card_OLD", "DAMAGED", DecisionMode.AUTOMATIC);
        request = new CardChangeRequest(request.requestId(), request.tenantId(), request.journey(), request.oldCardId(),
                request.reason(), Boolean.FALSE, request.addressRef(), request.addressChanged(), request.deliveryMethod(),
                request.consentVersion(), request.consentAtMillis(), request.channel(), null, null, null, request.decisionMode(),
                0, POLICY);
        WorkflowStub stub = change(WorkflowTypes.CARD_REPLACEMENT, Journey.REPLACE, request);
        otpVerified(stub);
        WorkflowOutcome outcome = result(stub);
        assertEquals(ErrorTypes.MOVED_TO_RECOVERY, outcome.reasonCode());
        WorkflowStub recovery = env.getWorkflowClient().newUntypedWorkflowStub(WorkflowTypes.caseWorkflowId("bank-a", "rpl-lost-rc"));
        awaitPending(recovery, ReviewKind.CASE_TRANSACTIONS);
        assertEquals("BLOCKED", partners.status("card_OLD"));
    }

    @Test
    void replacementRejectedOnEligibilityCreatesNothing() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        partners.outcomes.put("ELIGIBILITY", "NOT_ELIGIBLE");
        WorkflowStub stub = change(WorkflowTypes.CARD_REPLACEMENT, Journey.REPLACE,
                changeRequest("rpl-reject", Journey.REPLACE, "card_OLD", "DAMAGED", DecisionMode.AUTOMATIC));
        otpVerified(stub);
        decide(stub, ReviewKind.ELIGIBILITY_REVIEW, ReviewAction.REJECT);
        WorkflowOutcome outcome = result(stub);
        assertEquals("ACCOUNT_NOT_IN_GOOD_STANDING", outcome.reasonCode());
        assertFalse(partners.called("createPhysicalCard", ""));
        assertFalse(partners.called("chargeFee", ""));
    }

    @Test
    void replacingAnAlreadyReplacedCardIsRefused() {
        partners.addCard("card_OLD", "REPLACED", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = change(WorkflowTypes.CARD_REPLACEMENT, Journey.REPLACE,
                changeRequest("rpl-twice", Journey.REPLACE, "card_OLD", "DAMAGED", DecisionMode.AUTOMATIC));
        otpVerified(stub);
        assertEquals(ErrorTypes.INVALID_CARD_STATE, result(stub).reasonCode());
    }

    // ---------- reissue ----------

    @Test
    void stolenCardReissueBlocksFirstAndNeedsANewNumberAndPin() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = change(WorkflowTypes.PHYSICAL_REISSUE, Journey.REISSUE,
                changeRequest("ris", Journey.REISSUE, "card_OLD", "STOLEN", DecisionMode.AUTOMATIC));
        otpVerified(stub);
        produce(stub, 1);
        assertEquals("BLOCKED", partners.status("card_OLD"));
        deliver(stub);
        activate(stub, true);
        assertEquals(CardStatus.ACTIVE, result(stub).status());
        CardProgress p = progress(stub);
        assertEquals("NEW_NUMBER", step(p, "createNewCard").note());
        assertEquals("CLOSED", partners.status("card_OLD"));
        assertEquals("0", p.facts().get("feeMinor"));
    }

    @Test
    void reissueFailingAfterCreationIsUndone() {
        partners.addCard("card_OLD", "BLOCKED", "DEBIT", "issue-1", null, true);
        partners.business.put("courier", "ADDRESS_UNDELIVERABLE");
        WorkflowStub stub = change(WorkflowTypes.PHYSICAL_REISSUE, Journey.REISSUE,
                changeRequest("ris-undo", Journey.REISSUE, "card_OLD", "LOST", DecisionMode.AUTOMATIC));
        otpVerified(stub);
        produce(stub, 1);
        WorkflowOutcome outcome = result(stub);
        assertEquals("ADDRESS_UNDELIVERABLE", outcome.reasonCode());
        assertTrue(partners.called("releaseCard", ""));
        assertTrue(partners.called("reverseFee", ""));
        assertEquals(RequestStatus.REJECTED, progress(stub).requestStatus());
    }

    // ---------- renewal ----------

    @Test
    void renewalRunsWithoutTheCustomerAndClosesTheOldCardOnActivation() {
        partners.addCard("card_OLD", "ACTIVE", "CREDIT", "issue-1", Long.MAX_VALUE / 2, true);
        WorkflowStub stub = change(WorkflowTypes.CARD_RENEWAL, Journey.RENEW,
                changeRequest("rnw", Journey.RENEW, "card_OLD", "EXPIRING", DecisionMode.AUTOMATIC));
        decide(stub, ReviewKind.RENEWAL_OFFER, new ReviewDecision(ReviewAction.CONTINUE, "customer-1", Actor.CUSTOMER,
                null, null, null, null));
        fulfil(stub, false);
        assertEquals(CardStatus.ACTIVE, result(stub).status());
        assertEquals("CLOSED", partners.status("card_OLD"));
        assertTrue(step(progress(stub), "retireOldCard").note().startsWith("ACTIVATION_FIRST"));
    }

    @Test
    void unusedCardRenewalNeedsAPerson() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", Long.MAX_VALUE / 2, false);
        WorkflowStub stub = change(WorkflowTypes.CARD_RENEWAL, Journey.RENEW,
                changeRequest("rnw-unused", Journey.RENEW, "card_OLD", "EXPIRING", DecisionMode.AUTOMATIC));
        assertTrue(awaitPending(stub, ReviewKind.ELIGIBILITY_REVIEW).recommendation().contains("UNUSED_CARD"));
    }

    @Test
    void declinedRenewalLetsTheOldCardEndAtExpiry() {
        long expiresAt = System.currentTimeMillis() + 120_000;
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", expiresAt, true);
        WorkflowStub stub = change(WorkflowTypes.CARD_RENEWAL, Journey.RENEW,
                changeRequest("rnw-no", Journey.RENEW, "card_OLD", "EXPIRING", DecisionMode.AUTOMATIC));
        decide(stub, ReviewKind.RENEWAL_OFFER, new ReviewDecision(ReviewAction.DECLINE, "customer-1", Actor.CUSTOMER,
                null, null, null, null));
        WorkflowOutcome outcome = result(stub);
        assertEquals(ErrorTypes.RENEWAL_DECLINED, outcome.reasonCode());
        assertEquals("EXPIRED", partners.status("card_OLD"));
        assertFalse(partners.called("createPhysicalCard", ""));
    }

    @Test
    void oldCardExpiringFirstIsExpiredWhileTheRenewalContinues() {
        long expiresAt = System.currentTimeMillis() + 600_000;
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", expiresAt, true);
        CardChangeRequest base = changeRequest("rnw-race", Journey.RENEW, "card_OLD", "EXPIRING", DecisionMode.AUTOMATIC);
        // A long activation window, so skipping past the old card's expiry does not also expire activation.
        JourneyPolicy longWindow = new JourneyPolicy(300, 900, 3600, 3600, 90, 60, 60, 20, 2, 2, 3, 30 * 24 * 3600, true,
                49_900L, 19_900L);
        WorkflowStub stub = change(WorkflowTypes.CARD_RENEWAL, Journey.RENEW, new CardChangeRequest(base.requestId(),
                base.tenantId(), base.journey(), base.oldCardId(), base.reason(), base.stillHeld(), base.addressRef(),
                base.addressChanged(), base.deliveryMethod(), base.consentVersion(), base.consentAtMillis(), base.channel(), null,
                null, null, base.decisionMode(), 0, longWindow));
        decide(stub, ReviewKind.RENEWAL_OFFER, new ReviewDecision(ReviewAction.CONTINUE, "customer-1", Actor.CUSTOMER,
                null, null, null, null));
        produce(stub, 1);
        deliver(stub);
        awaitPending(stub, ReviewKind.ACTIVATION);
        // The old card's expiry timer fires first; the customer then activates the new card.
        env.sleep(java.time.Duration.ofSeconds(620));
        activate(stub, false);
        assertEquals(CardStatus.ACTIVE, result(stub).status());
        assertEquals("EXPIRED", partners.status("card_OLD"));
        assertTrue(step(progress(stub), "retireOldCard").note().startsWith("EXPIRY_FIRST"));
    }

    @Test
    void renewalCheckStartsOneRenewalPerCardAndNeverTwice() {
        partners.addCard("card_A", "ACTIVE", "DEBIT", "issue-a", 1_900_000_000_000L, true);
        partners.addCard("card_B", "ACTIVE", "CREDIT", "issue-b", 1_900_000_000_000L, true);
        CardProgress first = sweep("run-1");
        assertEquals("2", first.facts().get("started"));
        CardProgress second = sweep("run-2");
        assertEquals("0", second.facts().get("started"));
        assertEquals("2", second.facts().get("alreadyRenewing"));
        WorkflowStub renewal = env.getWorkflowClient().newUntypedWorkflowStub(
                WorkflowTypes.cardWorkflowId("bank-a", first.facts().get("renewalRequests").split(",")[0]));
        assertEquals(Journey.RENEW, progress(renewal).journey());
    }

    private CardProgress sweep(String runId) {
        WorkflowStub stub = env.getWorkflowClient().newUntypedWorkflowStub(WorkflowTypes.RENEWAL_SWEEP,
                WorkflowOptions.newBuilder().setTaskQueue(QUEUE).setWorkflowId(WorkflowTypes.sweepWorkflowId("bank-a", runId)).build());
        stub.start(new RenewalSweepRequest("bank-a", runId, DecisionMode.AUTOMATIC, 0, POLICY, null, null, null));
        return stub.getResult(CardProgress.class);
    }
}
