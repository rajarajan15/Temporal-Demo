package com.occlet.issuance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import com.occlet.issuance.contracts.Actor;
import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.CardProgress;
import com.occlet.issuance.contracts.CardType;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.FundingType;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.JourneyPolicy;
import com.occlet.issuance.contracts.PartnerEvent;
import com.occlet.issuance.contracts.PhysicalCardRequest;
import com.occlet.issuance.contracts.ProblemReason;
import com.occlet.issuance.contracts.RecoveryRequest;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewItem;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.contracts.SearchAttributeNames;
import com.occlet.issuance.contracts.StepRecord;
import com.occlet.issuance.contracts.StepState;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import com.occlet.issuance.engine.CardSearchAttributes;
import io.temporal.api.enums.v1.IndexedValueType;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.client.WorkflowUpdateException;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * Drives physical journeys on Temporal's in-memory test server. Decisions, OTP results and partner
 * events are sent the way the API and mocks send them. Waiting for a decision polls the progress
 * query in real time, so no timer fires unless a test skips time on purpose.
 */
abstract class JourneyTestBase {
    static final String QUEUE = "physical-test";
    static final JourneyPolicy POLICY = new JourneyPolicy(300, 900, 180, 60, 90, 60, 60, 20, 2, 2, 3,
            30 * 24 * 3600, true, 49_900L, 19_900L);

    TestWorkflowEnvironment env;
    FakePhysicalActivities partners;

    @BeforeEach
    void start() {
        env = TestWorkflowEnvironment.newInstance();
        SearchAttributeNames.ALL.forEach(name -> env.registerSearchAttribute(name, IndexedValueType.INDEXED_VALUE_TYPE_KEYWORD));
        partners = new FakePhysicalActivities();
        Worker worker = env.newWorker(QUEUE);
        worker.registerWorkflowImplementationTypes(PhysicalCardWorkflowImpl.class, CardRecoveryWorkflowImpl.class,
                CardReplacementWorkflowImpl.class, PhysicalReissueWorkflowImpl.class, CardRenewalWorkflowImpl.class,
                RenewalSweepWorkflowImpl.class);
        worker.registerActivitiesImplementations(partners);
        env.start();
    }

    @AfterEach
    void stop() {
        env.close();
    }

    // ---------- starting ----------

    static PhysicalCardRequest debit(String id, DecisionMode mode) {
        return request(id, FundingType.DEBIT, "PHYSICAL_DEBIT_STANDARD", mode, null, null, null);
    }

    static PhysicalCardRequest credit(String id, DecisionMode mode, String incomeBand) {
        return request(id, FundingType.CREDIT, "PHYSICAL_CREDIT_STANDARD", mode, incomeBand, 300_000L, null);
    }

    static PhysicalCardRequest request(String id, FundingType funding, String product, DecisionMode mode, String income,
            Long limit, String raisedBy) {
        return new PhysicalCardRequest(id, "bank-a", CardType.PHYSICAL, funding, product, "customer-1", "account-1",
                raisedBy == null ? "APP" : "BRANCH", raisedBy, "name-1", "address-1", "COURIER", income, limit, "KFS_V1",
                "CONSENT_V1", 1_700_000_000_000L, funding == FundingType.CREDIT ? List.of("income-declaration-1") : List.of(),
                mode, 0, POLICY);
    }

    WorkflowStub issue(PhysicalCardRequest request) {
        WorkflowStub stub = stub(WorkflowTypes.PHYSICAL_CARD, WorkflowTypes.cardWorkflowId("bank-a", request.requestId()),
                Journey.ISSUE, request.requestId());
        stub.start(request);
        return stub;
    }

    WorkflowStub change(String type, Journey journey, CardChangeRequest request) {
        WorkflowStub stub = stub(type, WorkflowTypes.cardWorkflowId("bank-a", request.requestId()), journey, request.requestId());
        stub.start(request);
        return stub;
    }

    WorkflowStub recover(String caseId, String cardId, ProblemReason reason) {
        WorkflowStub stub = stub(WorkflowTypes.CARD_RECOVERY, WorkflowTypes.caseWorkflowId("bank-a", caseId), Journey.RECOVERY, caseId);
        stub.start(new RecoveryRequest(caseId, "bank-a", cardId, reason, "APP", "CUSTOMER", DecisionMode.AUTOMATIC, 0, POLICY));
        return stub;
    }

    static CardChangeRequest changeRequest(String id, Journey journey, String oldCardId, String reason, DecisionMode mode) {
        return new CardChangeRequest(id, "bank-a", journey, oldCardId, reason, Boolean.TRUE, "address-1", Boolean.FALSE, "COURIER",
                "CONSENT_V1", 1_700_000_000_000L, "APP", null, null, null, mode, 0, POLICY);
    }

    private WorkflowStub stub(String type, String workflowId, Journey journey, String requestId) {
        return env.getWorkflowClient().newUntypedWorkflowStub(type, WorkflowOptions.newBuilder()
                .setWorkflowId(workflowId)
                .setTaskQueue(QUEUE)
                .setTypedSearchAttributes(CardSearchAttributes.journey("bank-a", requestId, journey.name(), "customer-1", null))
                .build());
    }

    // ---------- observing ----------

    CardProgress progress(WorkflowStub stub) {
        return stub.query(WorkflowTypes.PROGRESS_QUERY, CardProgress.class);
    }

    /** Waits, in real time, until the request parks for this kind of decision. */
    ReviewItem awaitPending(WorkflowStub stub, ReviewKind kind) {
        long until = System.currentTimeMillis() + 15_000;
        CardProgress last = null;
        while (System.currentTimeMillis() < until) {
            last = progress(stub);
            if (last.pendingReview() != null && last.pendingReview().kind() == kind) {
                return last.pendingReview();
            }
            if (Boolean.TRUE.equals(last.finished())) {
                break;
            }
            pause();
        }
        fail("Expected " + kind + " but was " + (last == null ? null : last.pendingReview()) + ", status "
                + (last == null ? null : last.status() + "/" + last.reasonCode()));
        return null;
    }

    /** Waits, in real time, until the step is in the given state. */
    void awaitStep(WorkflowStub stub, String name, StepState state) {
        long until = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < until) {
            StepRecord step = step(progress(stub), name);
            if (step != null && step.state() == state) {
                return;
            }
            pause();
        }
        fail("Step " + name + " never reached " + state + ": " + step(progress(stub), name));
    }

    static StepRecord step(CardProgress progress, String name) {
        return progress.steps().stream().filter(s -> s.name().equals(name)).findFirst().orElse(null);
    }

    WorkflowOutcome result(WorkflowStub stub) {
        return stub.getResult(WorkflowOutcome.class);
    }

    // ---------- acting ----------

    void decide(WorkflowStub stub, ReviewKind kind, ReviewAction action) {
        decide(stub, kind, new ReviewDecision(action, "ops-2", awaitPending(stub, kind).actor(),
                action == ReviewAction.REJECT ? kind.rejectReasons().get(0) : null, null, null, null));
    }

    void decide(WorkflowStub stub, ReviewKind kind, ReviewDecision decision) {
        awaitPending(stub, kind);
        stub.startUpdate(io.temporal.client.UpdateOptions.newBuilder(Object.class)
                .setUpdateName(WorkflowTypes.REVIEW_UPDATE)
                .setUpdateId("u-" + UUID.randomUUID())
                .setWaitForStage(io.temporal.client.WorkflowUpdateStage.COMPLETED)
                .build(), decision).getResult();
    }

    /** Expects the validator to refuse the decision with this code. */
    void refused(WorkflowStub stub, ReviewDecision decision, String code) {
        try {
            stub.update(WorkflowTypes.REVIEW_UPDATE, Object.class, decision);
            fail("Expected " + code);
        } catch (WorkflowUpdateException e) {
            assertEquals(code, ((ApplicationFailure) e.getCause()).getType());
        }
    }

    void otpVerified(WorkflowStub stub) {
        decide(stub, ReviewKind.OTP_ENTRY, new ReviewDecision(ReviewAction.OTP_VERIFIED, "api", Actor.SYSTEM, null, null, null, null));
    }

    void otpWrong(WorkflowStub stub, int attemptsLeft) {
        decide(stub, ReviewKind.OTP_ENTRY, new ReviewDecision(ReviewAction.OTP_WRONG, "api", Actor.SYSTEM, null, null, null,
                String.valueOf(attemptsLeft)));
    }

    void event(WorkflowStub stub, String type, String ref) {
        stub.signal(WorkflowTypes.PARTNER_EVENT_SIGNAL, new PartnerEvent("evt-" + UUID.randomUUID(), "TEST", type, null, ref, null));
    }

    /** The bureau accepts and makes the card on the given order. */
    void produce(WorkflowStub stub, int attempt) {
        awaitStep(stub, JourneyPlans.AWAIT_BUREAU_RECEIPT, StepState.WAITING);
        event(stub, PartnerEvent.BUREAU_ACCEPTED, "submitToBureau-" + attempt);
        event(stub, PartnerEvent.CARD_PRODUCED, "submitToBureau-" + attempt);
    }

    void deliver(WorkflowStub stub) {
        awaitStep(stub, JourneyPlans.DISPATCH_CARD, StepState.WAITING);
        event(stub, PartnerEvent.DISPATCHED, "dispatchCard-1");
        event(stub, PartnerEvent.DELIVERED, "dispatchCard-1");
    }

    /** Start, OTP, PIN (if asked), then keep default controls. */
    void activate(WorkflowStub stub, boolean pin) {
        decide(stub, ReviewKind.ACTIVATION, ReviewAction.START);
        otpVerified(stub);
        if (pin) {
            decide(stub, ReviewKind.PIN_ENTRY, ReviewAction.PIN_SET);
        }
        decide(stub, ReviewKind.CONTROLS, ReviewAction.SKIP);
    }

    /** Production, delivery and activation of a clean card. */
    void fulfil(WorkflowStub stub, boolean pin) {
        produce(stub, 1);
        deliver(stub);
        activate(stub, pin);
    }

    static void pause() {
        try {
            Thread.sleep(25);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
