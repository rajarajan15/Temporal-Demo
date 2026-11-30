package com.occlet.issuance.workflows;

import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.CardInfo;
import com.occlet.issuance.contracts.CardRef;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.CardSuperseded;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.ProblemReason;
import com.occlet.issuance.contracts.RecoveryRequest;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import com.occlet.issuance.engine.CardSearchAttributes;
import com.occlet.issuance.engine.StepRunner;
import io.temporal.api.enums.v1.ParentClosePolicy;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.failure.ChildWorkflowFailure;
import io.temporal.workflow.Async;
import io.temporal.workflow.ChildWorkflowOptions;
import io.temporal.workflow.SignalExternalWorkflowException;
import io.temporal.workflow.Workflow;
import java.util.ArrayList;
import java.util.List;

/**
 * Protects the customer first, then restores access or hands over to a new card (spec C1 to C12).
 * A lost or stolen card is blocked before anything else is discussed, and a permanently blocked card
 * is never unblocked. The next journey starts as a child that keeps running after this case closes.
 */
public class CardRecoveryWorkflowImpl extends JourneySupport implements CardRecoveryWorkflow {
    private RecoveryRequest request;
    private CardInfo card;

    @Override
    public WorkflowOutcome recover(RecoveryRequest input) {
        request = input;
        start(Journey.RECOVERY, JourneyPlans.recovery(), input.tenantId(), input.caseId(), input.policy(), input.decisionMode(),
                input.demoPaceSeconds(), null, null);
        // A case is a protective action: there is nothing to cancel once it is open.
        steps.markPointOfNoReturn();
        ProblemReason reason = input.reason();
        steps.fact("problem", reason.name());
        steps.fact("oldCardId", input.cardId());
        cardId = input.cardId();
        try {
            steps.recordDone("openCase", "BANK".equals(input.reportedBy()) ? "DETECTED_BY_BANK" : "REPORTED_" + input.channel());
            steps.setRequestStatus(RequestStatus.IN_CHECKS);
            // C2: the app session is the verification (simulated); a protective block never waits for more.
            steps.recordDone("verifyReporter", "BANK".equals(input.reportedBy()) ? "NOT_NEEDED_BANK_DETECTED" : "APP_SESSION");

            card = steps.auto("classifyProblem", null, () -> reads.getCard(cmd("classifyProblem")));
            customerRef = card.customerRef();
            steps.fact("customerRef", customerRef);
            steps.recordCard(new CardRef(card.cardId(), null));
            steps.moveTo(CardStatus.valueOf(card.status()));
            steps.note("classifyProblem", reason.atRisk() ? "AT_RISK" : reason.name());

            protect(reason);
            ProblemReason effective = resolve(reason);
            chooseNext(effective);
            steps.recordDone("closeCase", "EVIDENCE_RECORDED");
            return steps.end(steps.status(), null, RequestStatus.COMPLETED);
        } catch (ActivityFailure failure) {
            if (StepRunner.isBusinessFailure(failure)) {
                return steps.end(steps.status(), StepRunner.businessCode(failure), RequestStatus.REJECTED);
            }
            return steps.end(steps.status(), ErrorTypes.RETRIES_EXHAUSTED, RequestStatus.CANCELLED);
        } catch (StepRunner.Stop stop) {
            return steps.end(steps.status(), stop.reason(), RequestStatus.CANCELLED);
        }
    }

    /** C4 to C6: lock or block at once, refuse the card everywhere, confirm with a reference. */
    private void protect(ProblemReason reason) {
        String op = switch (reason) {
            case MISPLACED, CAPTURED_BY_ATM -> "LOCK";
            case LOST, STOLEN, FRAUD, NOT_RECEIVED -> "HOTLIST";
            case CLOSE_REQUESTED -> "CLOSE";
            default -> null;
        };
        if (op == null) {
            steps.skip("protectCard", "NO_BLOCK_NEEDED");
            steps.skip("syncChannels", "NO_CHANGE");
        } else {
            String status = steps.auto("protectCard", null, () -> cardOp("protectCard", op));
            steps.moveTo(CardStatus.valueOf(status));
            steps.note("protectCard", status);
            supersedeRunningJourney(reason);
            steps.autoRun("syncChannels", null, () -> cardOp("syncChannels", "NETWORK_SYNC"));
            steps.note("syncChannels", "SWITCH_NETWORK_WALLETS");
        }
        notifyCustomer("confirmToCustomer", "CASE_CONFIRMED");
        steps.note("confirmToCustomer", request.caseId());
    }

    /**
     * A journey still running for this card (for example the card is in transit, or being produced)
     * is told to stop, so it does not keep producing, delivering or activating a card that is now
     * blocked or closed. The target comes from the processor's record of the card, never from visibility.
     */
    private void supersedeRunningJourney(ProblemReason reason) {
        if (reason == ProblemReason.MISPLACED || reason == ProblemReason.CAPTURED_BY_ATM || card.originRequestId() == null) {
            return;
        }
        try {
            Workflow.newUntypedExternalWorkflowStub(WorkflowTypes.cardWorkflowId(request.tenantId(), card.originRequestId()))
                    .signal(WorkflowTypes.SUPERSEDED_SIGNAL, new CardSuperseded(request.caseId(), reason.name()));
            steps.fact("supersededRequest", card.originRequestId());
        } catch (SignalExternalWorkflowException | ApplicationFailure finishedOrUnknown) {
            // The card's journey has already finished (the server answers NOT_FOUND): nothing to stop.
            steps.fact("supersededRequest", null);
        }
    }

    /** C7 to C10, by problem. Returns the problem the next journey is chosen for. */
    private ProblemReason resolve(ProblemReason reason) {
        steps.setRequestStatus(RequestStatus.IN_REVIEW);
        if (reason.atRisk() || reason == ProblemReason.MISPLACED) {
            ReviewDecision transactions = steps.decide(ReviewKind.CASE_TRANSACTIONS, "reviewTransactions", null, "RECENT_ACTIVITY",
                    ReviewKind.CASE_TRANSACTIONS.actions(), seconds(policy.customerResponseSeconds()));
            boolean dispute = transactions != null && transactions.action() == ReviewAction.REPORT_UNKNOWN;
            steps.recordDone("reviewTransactions", dispute ? "DISPUTE_FLAGGED" : "ALL_RECOGNISED");
            if (dispute) {
                steps.fact("dispute", "OPENED");
            }
        } else {
            steps.skip("reviewTransactions", "NOT_NEEDED");
        }

        ProblemReason effective = reason;
        if (reason == ProblemReason.MISPLACED) {
            ReviewDecision found = steps.decide(ReviewKind.CASE_FOUND, "unlockFoundCard", null, "TEMP_LOCKED",
                    ReviewKind.CASE_FOUND.actions(), seconds(policy.customerResponseSeconds()));
            if (found != null && found.action() == ReviewAction.FOUND) {
                verifyByOtp("unlockFoundCard");
                unlock("unlockFoundCard", "UNLOCKED_FOUND");
            } else {
                // Not found, or no answer: treat it as lost. The card is blocked for good and reissued.
                String status = steps.auto("unlockFoundCard", null, () -> cardOp("unlockFoundCard-hotlist", "HOTLIST"));
                steps.moveTo(CardStatus.valueOf(status));
                steps.note("unlockFoundCard", found == null ? "NO_ANSWER_TREATED_AS_LOST" : "NOT_FOUND_BLOCKED");
                supersedeRunningJourney(ProblemReason.LOST);
                effective = ProblemReason.LOST;
            }
        } else {
            steps.skip("unlockFoundCard", reason.atRisk() ? "PERMANENT_BLOCK_NEVER_UNBLOCKED" : "NOT_NEEDED");
        }

        if (reason == ProblemReason.FORGOT_PIN || reason == ProblemReason.PIN_ATTEMPTS_EXCEEDED) {
            if (reason == ProblemReason.PIN_ATTEMPTS_EXCEEDED) {
                verifyByOtp("recoverPin");
            }
            steps.decide(ReviewKind.PIN_ENTRY, "recoverPin", null, "GREEN_PIN", List.of(ReviewAction.PIN_SET), null);
            steps.run("recoverPin", null, () -> cardOp("recoverPin", "PIN_RESET"));
            steps.note("recoverPin", "NEW_GREEN_PIN_SET");
        } else {
            steps.skip("recoverPin", "NOT_NEEDED");
        }

        if (reason == ProblemReason.CAPTURED_BY_ATM) {
            ReviewDecision decision = steps.decide(ReviewKind.CASE_CAPTURED, "handleCapturedCard", null, "HELD_AT_ATM",
                    ReviewKind.CASE_CAPTURED.actions(), null);
            if (decision.action() == ReviewAction.RETURN_TO_CUSTOMER) {
                verifyByOtp("handleCapturedCard");
                unlock("handleCapturedCard", "RETURNED_TO_VERIFIED_CUSTOMER");
            } else {
                String status = steps.auto("handleCapturedCard", null, () -> cardOp("handleCapturedCard-hotlist", "HOTLIST"));
                steps.moveTo(CardStatus.valueOf(status));
                steps.note("handleCapturedCard", "DESTROYED");
                effective = ProblemReason.DAMAGED;
            }
        } else {
            steps.skip("handleCapturedCard", "NOT_NEEDED");
        }
        return effective;
    }

    private void unlock(String step, String note) {
        String status = steps.auto(step, null, () -> cardOp(step + "-unlock", "UNLOCK"));
        steps.moveTo(CardStatus.valueOf(status));
        steps.note(step, note);
    }

    /** C11: nothing, a replacement or a reissue, with the customer's explicit consent. */
    private void chooseNext(ProblemReason effective) {
        List<ReviewAction> options = new ArrayList<>();
        options.add(ReviewAction.NOTHING);
        if (effective.atRisk() || effective == ProblemReason.LOST) {
            options.add(ReviewAction.REISSUE);
        } else if (effective == ProblemReason.DAMAGED && !"CLOSED".equals(steps.status().name())) {
            options.add(ReviewAction.REPLACEMENT);
        }
        if (options.size() == 1) {
            steps.skip("chooseNextJourney", "NOTHING_NEEDED");
            return;
        }
        ReviewDecision choice = steps.decide(ReviewKind.CASE_NEXT, "chooseNextJourney", null, options.get(1).name(), options,
                seconds(policy.customerResponseSeconds()));
        if (choice == null || choice.action() == ReviewAction.NOTHING) {
            steps.recordDone("chooseNextJourney", choice == null ? "NO_ANSWER_CARD_STAYS_BLOCKED" : "NOTHING");
            return;
        }
        boolean reissue = choice.action() == ReviewAction.REISSUE;
        String nextId = request.caseId() + (reissue ? "-ri" : "-rp");
        String reason = reissue ? (effective == ProblemReason.LOST ? "LOST" : effective.name())
                : (request.reason() == ProblemReason.CAPTURED_BY_ATM ? "DESTROYED" : "DAMAGED");
        CardChangeRequest next = new CardChangeRequest(nextId, request.tenantId(), reissue ? Journey.REISSUE : Journey.REPLACE,
                card.cardId(), reason, Boolean.TRUE, null, Boolean.FALSE, "COURIER", "CONSENT_V1",
                Workflow.currentTimeMillis(), "APP", null, request.caseId(), null, request.decisionMode(),
                request.demoPaceSeconds(), request.policy());
        steps.run("chooseNextJourney", null, () -> startChild(next));
        steps.note("chooseNextJourney", (reissue ? "REISSUE_" : "REPLACEMENT_") + nextId);
        steps.fact("nextRequestId", nextId);
        steps.fact("nextJourney", next.journey().name());
    }

    /** Starts the next journey and waits only until it has started (parent close policy ABANDON). */
    private void startChild(CardChangeRequest next) {
        ChildWorkflowOptions options = ChildWorkflowOptions.newBuilder()
                .setWorkflowId(WorkflowTypes.cardWorkflowId(next.tenantId(), next.requestId()))
                .setParentClosePolicy(ParentClosePolicy.PARENT_CLOSE_POLICY_ABANDON)
                .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                .setTypedSearchAttributes(CardSearchAttributes.journey(next.tenantId(), next.requestId(), next.journey().name(),
                        customerRef, next.oldCardId()))
                .build();
        try {
            if (next.journey() == Journey.REISSUE) {
                PhysicalReissueWorkflow child = Workflow.newChildWorkflowStub(PhysicalReissueWorkflow.class, options);
                Async.function(child::reissue, next);
                Workflow.getWorkflowExecution(child).get();
            } else {
                CardReplacementWorkflow child = Workflow.newChildWorkflowStub(CardReplacementWorkflow.class, options);
                Async.function(child::replace, next);
                Workflow.getWorkflowExecution(child).get();
            }
        } catch (ChildWorkflowFailure alreadyStarted) {
            // The same next journey was already started for this case: nothing more to do.
            steps.note("chooseNextJourney", "ALREADY_STARTED");
        }
    }
}
