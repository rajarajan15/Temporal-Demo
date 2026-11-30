package com.occlet.issuance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.occlet.issuance.contracts.Actor;
import com.occlet.issuance.contracts.CardProgress;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.ProblemReason;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewItem;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.contracts.StepState;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.client.WorkflowStub;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Recovery, spec C1 to C12: each kind of problem, the hand-over to a new card, and the supersede signal. */
class CardRecoveryWorkflowTest extends JourneyTestBase {
    private static ReviewDecision customer(ReviewAction action) {
        return new ReviewDecision(action, "customer-1", Actor.CUSTOMER, null, null, null, null);
    }

    @Test
    void lostCardIsBlockedFirstThenReissuedAsAChildThatOutlivesTheCase() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = recover("case-lost", "card_OLD", ProblemReason.LOST);
        decide(stub, ReviewKind.CASE_TRANSACTIONS, customer(ReviewAction.ALL_MINE));
        ReviewItem next = awaitPending(stub, ReviewKind.CASE_NEXT);
        assertEquals(List.of(ReviewAction.NOTHING, ReviewAction.REISSUE), next.allowedActions());
        // Replacement is not offered for an at-risk card: the validator refuses it.
        refused(stub, customer(ReviewAction.REPLACEMENT), ErrorTypes.ACTION_NOT_ALLOWED);
        decide(stub, ReviewKind.CASE_NEXT, customer(ReviewAction.REISSUE));
        WorkflowOutcome outcome = result(stub);

        assertEquals(CardStatus.BLOCKED, outcome.status());
        assertEquals("BLOCKED", partners.status("card_OLD"));
        CardProgress p = progress(stub);
        assertEquals(RequestStatus.COMPLETED, p.requestStatus());
        assertEquals("case-lost-ri", p.facts().get("nextRequestId"));
        // The block came before anything else was discussed.
        List<String> calls = List.copyOf(partners.calls);
        assertTrue(calls.indexOf("cardOperation:protectCard/HOTLIST") < calls.indexOf("notifyCustomer:confirmToCustomer-CASE_CONFIRMED"));

        // The reissue keeps running after the case closed (parent close policy ABANDON).
        WorkflowStub reissue = env.getWorkflowClient().newUntypedWorkflowStub(WorkflowTypes.cardWorkflowId("bank-a", "case-lost-ri"));
        assertEquals(Journey.REISSUE, progress(reissue).journey());
        // Verified in the case, eligible and clean: automatic mode needs nobody until production.
        fulfil(reissue, true);
        assertEquals(CardStatus.ACTIVE, result(reissue).status());
        assertEquals("CLOSED", partners.status("card_OLD"));
    }

    @Test
    void misplacedCardIsLockedThenUnlockedWhenFound() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = recover("case-found", "card_OLD", ProblemReason.MISPLACED);
        awaitPending(stub, ReviewKind.CASE_TRANSACTIONS);
        assertEquals("TEMP_LOCKED", partners.status("card_OLD"));
        decide(stub, ReviewKind.CASE_TRANSACTIONS, customer(ReviewAction.ALL_MINE));
        decide(stub, ReviewKind.CASE_FOUND, customer(ReviewAction.FOUND));
        otpVerified(stub);
        WorkflowOutcome outcome = result(stub);
        assertEquals(CardStatus.ACTIVE, outcome.status());
        assertEquals(StepState.SKIPPED, step(progress(stub), "chooseNextJourney").state());
    }

    @Test
    void misplacedCardNotFoundIsBlockedForGoodAndNeverUnblocked() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = recover("case-notfound", "card_OLD", ProblemReason.MISPLACED);
        decide(stub, ReviewKind.CASE_TRANSACTIONS, customer(ReviewAction.REPORT_UNKNOWN));
        decide(stub, ReviewKind.CASE_FOUND, customer(ReviewAction.NOT_FOUND));
        decide(stub, ReviewKind.CASE_NEXT, customer(ReviewAction.NOTHING));
        assertEquals(CardStatus.BLOCKED, result(stub).status());
        CardProgress p = progress(stub);
        assertEquals("OPENED", p.facts().get("dispute"));
        assertEquals("NOT_FOUND_BLOCKED", step(p, "unlockFoundCard").note());
    }

    @Test
    void forgottenPinGetsANewGreenPin() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = recover("case-pin", "card_OLD", ProblemReason.FORGOT_PIN);
        decide(stub, ReviewKind.PIN_ENTRY, customer(ReviewAction.PIN_SET));
        assertEquals(CardStatus.ACTIVE, result(stub).status());
        assertTrue(partners.called("cardOperation", "recoverPin/PIN_RESET"));
        assertFalse(partners.called("cardOperation", "protectCard"));
    }

    @Test
    void pinAttemptsExceededNeedsAnOtpBeforeTheReset() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = recover("case-pin-tries", "card_OLD", ProblemReason.PIN_ATTEMPTS_EXCEEDED);
        otpVerified(stub);
        decide(stub, ReviewKind.PIN_ENTRY, customer(ReviewAction.PIN_SET));
        assertEquals(CardStatus.ACTIVE, result(stub).status());
    }

    @Test
    void cardCapturedByAnAtmIsDestroyedAndReplaced() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = recover("case-atm", "card_OLD", ProblemReason.CAPTURED_BY_ATM);
        decide(stub, ReviewKind.CASE_CAPTURED, ReviewAction.DESTROY);
        decide(stub, ReviewKind.CASE_NEXT, customer(ReviewAction.REPLACEMENT));
        result(stub);
        WorkflowStub replacement = env.getWorkflowClient().newUntypedWorkflowStub(
                WorkflowTypes.cardWorkflowId("bank-a", "case-atm-rp"));
        awaitStep(replacement, JourneyPlans.AWAIT_BUREAU_RECEIPT, StepState.WAITING);
        assertEquals("DESTROYED", progress(replacement).facts().get("reason"));
        // The bank was at fault, so no fee.
        assertEquals("0", progress(replacement).facts().get("feeMinor"));
    }

    @Test
    void capturedCardReturnedToTheVerifiedCustomerIsUnlocked() {
        partners.addCard("card_OLD", "ACTIVE", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = recover("case-atm-back", "card_OLD", ProblemReason.CAPTURED_BY_ATM);
        decide(stub, ReviewKind.CASE_CAPTURED, ReviewAction.RETURN_TO_CUSTOMER);
        otpVerified(stub);
        assertEquals(CardStatus.ACTIVE, result(stub).status());
    }

    @Test
    void notReceivedSupersedesTheJourneyStillDeliveringTheCard() {
        WorkflowStub issuance = issue(debit("in-transit", DecisionMode.AUTOMATIC));
        produce(issuance, 1);
        awaitStep(issuance, JourneyPlans.DISPATCH_CARD, StepState.WAITING);
        event(issuance, com.occlet.issuance.contracts.PartnerEvent.DISPATCHED, "dispatchCard-1");
        awaitStep(issuance, JourneyPlans.TRACK_SHIPMENT, StepState.WAITING);
        String cardId = progress(issuance).card().cardId();

        WorkflowStub stub = recover("case-transit", cardId, ProblemReason.NOT_RECEIVED);
        WorkflowOutcome stopped = result(issuance);
        assertEquals(CardStatus.CLOSED, stopped.status());
        assertEquals(ErrorTypes.SUPERSEDED_BY_RECOVERY, stopped.reasonCode());
        assertEquals("in-transit", progress(stub).facts().get("supersededRequest"));
        decide(stub, ReviewKind.CASE_TRANSACTIONS, customer(ReviewAction.ALL_MINE));
        decide(stub, ReviewKind.CASE_NEXT, customer(ReviewAction.NOTHING));
        result(stub);
    }

    @Test
    void closeRequestClosesTheCard() {
        partners.addCard("card_OLD", "ACTIVE", "CREDIT", "issue-1", null, true);
        WorkflowStub stub = recover("case-close", "card_OLD", ProblemReason.CLOSE_REQUESTED);
        assertEquals(CardStatus.CLOSED, result(stub).status());
        assertEquals("CLOSED", partners.status("card_OLD"));
    }

    @Test
    void unknownCardEndsTheCase() {
        WorkflowOutcome outcome = result(recover("case-unknown", "card_NONE", ProblemReason.LOST));
        assertEquals(ErrorTypes.CARD_NOT_FOUND, outcome.reasonCode());
    }

    @Test
    void unlockOfAHotlistedCardIsRefusedByTheProcessor() {
        partners.addCard("card_OLD", "BLOCKED", "DEBIT", "issue-1", null, true);
        WorkflowStub stub = recover("case-unblock", "card_OLD", ProblemReason.MISPLACED);
        WorkflowOutcome outcome = result(stub);
        // Locking a hotlisted card is not possible either: the case ends without touching it.
        assertEquals(RequestStatus.REJECTED, progress(stub).requestStatus());
        assertEquals(CardStatus.BLOCKED, outcome.status());
        assertEquals(ErrorTypes.INVALID_CARD_STATE, outcome.reasonCode());
    }
}
