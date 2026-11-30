package com.occlet.issuance.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.occlet.issuance.activities.PhysicalCardActivitiesImpl;
import com.occlet.issuance.contracts.Actor;
import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.CardProgress;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.CardType;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.FundingType;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.JourneyPolicy;
import com.occlet.issuance.contracts.PartnerEvent;
import com.occlet.issuance.contracts.PhysicalCardRequest;
import com.occlet.issuance.contracts.ProblemReason;
import com.occlet.issuance.contracts.RecoveryRequest;
import com.occlet.issuance.contracts.RenewalSweepRequest;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.contracts.SearchAttributeNames;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import com.occlet.issuance.engine.CardSearchAttributes;
import com.occlet.issuance.workflows.CardRecoveryWorkflowImpl;
import com.occlet.issuance.workflows.CardRenewalWorkflowImpl;
import com.occlet.issuance.workflows.CardReplacementWorkflowImpl;
import com.occlet.issuance.workflows.PhysicalCardWorkflowImpl;
import com.occlet.issuance.workflows.PhysicalReissueWorkflowImpl;
import com.occlet.issuance.workflows.RenewalSweepWorkflowImpl;
import io.temporal.api.enums.v1.IndexedValueType;
import io.temporal.client.UpdateOptions;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.client.WorkflowUpdateStage;
import io.temporal.common.WorkflowExecutionHistory;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.testing.WorkflowReplayer;
import io.temporal.worker.Worker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Every physical journey, run with the real activities over in-memory partners: its history must hold
 * no card number and no OTP, and must replay against the current code.
 *
 * <p>Histories checked in under {@code src/test/resources/histories} are replayed on every build, so a
 * change that would break a run in flight fails here (plan 3.2). Regenerate them with
 * {@code -Dhistories.export=true} only when a change is versioned with Workflow.getVersion.
 */
class PhysicalJourneyHistoryTest {
    private static final String QUEUE = "physical-history";
    private static final Path FIXTURES = Path.of("src", "test", "resources", "histories");
    private static final Class<?>[] IMPLEMENTATIONS = {PhysicalCardWorkflowImpl.class, CardRecoveryWorkflowImpl.class,
            CardReplacementWorkflowImpl.class, PhysicalReissueWorkflowImpl.class, CardRenewalWorkflowImpl.class,
            RenewalSweepWorkflowImpl.class};
    private static final JourneyPolicy POLICY = new JourneyPolicy(300, 900, 180, 60, 90, 60, 5, 5, 2, 2, 3, 2_592_000, true,
            49_900L, 19_900L);

    private TestWorkflowEnvironment env;
    private final java.util.concurrent.atomic.AtomicInteger ids = new java.util.concurrent.atomic.AtomicInteger();
    private InMemoryPartners partners;

    @BeforeEach
    void start() {
        env = TestWorkflowEnvironment.newInstance();
        SearchAttributeNames.ALL.forEach(name -> env.registerSearchAttribute(name, IndexedValueType.INDEXED_VALUE_TYPE_KEYWORD));
        partners = new InMemoryPartners();
        Worker worker = env.newWorker(QUEUE);
        worker.registerWorkflowImplementationTypes(IMPLEMENTATIONS);
        worker.registerActivitiesImplementations(new PhysicalCardActivitiesImpl(partners, partners, partners, partners, partners,
                partners, partners, partners, partners, 0));
        env.start();
    }

    @AfterEach
    void stop() {
        env.close();
    }

    @Test
    void issuanceHistoryIsCleanAndReplays() throws Exception {
        WorkflowStub stub = start(WorkflowTypes.PHYSICAL_CARD, WorkflowTypes.cardWorkflowId("bank-a", "h-issue"), Journey.ISSUE,
                "h-issue", new PhysicalCardRequest("h-issue", "bank-a", CardType.PHYSICAL, FundingType.CREDIT,
                        "PHYSICAL_CREDIT_STANDARD", "customer-1", "account-1", "APP", null, "name-1", "address-1", "COURIER", "HIGH",
                        300_000L, "KFS_V1", "CONSENT_V1", 1_700_000_000_000L, List.of("income-1"), DecisionMode.AUTOMATIC, 0, POLICY));
        fulfil(stub, true);
        assertEquals(CardStatus.ACTIVE, stub.getResult(WorkflowOutcome.class).status());
        verify(WorkflowTypes.cardWorkflowId("bank-a", "h-issue"), "issue-credit-happy");
    }

    @Test
    void recoveryAndReissueHistoriesAreCleanAndReplay() throws Exception {
        partners.addCard("card_HIST", "DEBIT", null);
        WorkflowStub stub = start(WorkflowTypes.CARD_RECOVERY, WorkflowTypes.caseWorkflowId("bank-a", "h-case"), Journey.RECOVERY,
                "h-case", new RecoveryRequest("h-case", "bank-a", "card_HIST", ProblemReason.STOLEN, "APP", "CUSTOMER",
                        DecisionMode.AUTOMATIC, 0, POLICY));
        decide(stub, ReviewKind.CASE_TRANSACTIONS, ReviewAction.ALL_MINE, Actor.CUSTOMER);
        decide(stub, ReviewKind.CASE_NEXT, ReviewAction.REISSUE, Actor.CUSTOMER);
        stub.getResult(WorkflowOutcome.class);
        WorkflowStub reissue = env.getWorkflowClient().newUntypedWorkflowStub(WorkflowTypes.cardWorkflowId("bank-a", "h-case-ri"));
        fulfil(reissue, true);
        assertEquals(CardStatus.ACTIVE, reissue.getResult(WorkflowOutcome.class).status());
        verify(WorkflowTypes.caseWorkflowId("bank-a", "h-case"), "recovery-stolen-reissue");
        verify(WorkflowTypes.cardWorkflowId("bank-a", "h-case-ri"), "reissue-from-case");
    }

    @Test
    void replacementAndRenewalHistoriesAreCleanAndReplay() throws Exception {
        partners.addCard("card_OLDA", "DEBIT", null);
        partners.addCard("card_OLDB", "CREDIT", Long.MAX_VALUE / 4);
        WorkflowStub replacement = start(WorkflowTypes.CARD_REPLACEMENT, WorkflowTypes.cardWorkflowId("bank-a", "h-rpl"),
                Journey.REPLACE, "h-rpl", change("h-rpl", Journey.REPLACE, "card_OLDA", "DAMAGED"));
        decide(replacement, ReviewKind.OTP_ENTRY, ReviewAction.OTP_VERIFIED, Actor.SYSTEM);
        fulfil(replacement, false);
        assertEquals(CardStatus.ACTIVE, replacement.getResult(WorkflowOutcome.class).status());
        verify(WorkflowTypes.cardWorkflowId("bank-a", "h-rpl"), "replacement-damaged");

        WorkflowStub sweep = env.getWorkflowClient().newUntypedWorkflowStub(WorkflowTypes.RENEWAL_SWEEP, WorkflowOptions.newBuilder()
                .setTaskQueue(QUEUE).setWorkflowId(WorkflowTypes.sweepWorkflowId("bank-a", "h-run")).build());
        sweep.start(new RenewalSweepRequest("bank-a", "h-run", DecisionMode.AUTOMATIC, 0, POLICY, null, null, null));
        CardProgress run = sweep.getResult(CardProgress.class);
        String renewalId = run.facts().get("renewalRequests").split(",")[0];
        WorkflowStub renewal = env.getWorkflowClient().newUntypedWorkflowStub(WorkflowTypes.cardWorkflowId("bank-a", renewalId));
        decide(renewal, ReviewKind.RENEWAL_OFFER, ReviewAction.CONTINUE, Actor.CUSTOMER);
        fulfil(renewal, false);
        assertEquals(CardStatus.ACTIVE, renewal.getResult(WorkflowOutcome.class).status());
        verify(WorkflowTypes.sweepWorkflowId("bank-a", "h-run"), "renewal-check");
        verify(WorkflowTypes.cardWorkflowId("bank-a", renewalId), "renewal");
    }

    /** Remake, redispatch, return, destruction, then the whole saga in reverse. */
    @Test
    void failedProductionAndDeliveryHistoryIsCleanAndReplays() throws Exception {
        WorkflowStub stub = start(WorkflowTypes.PHYSICAL_CARD, WorkflowTypes.cardWorkflowId("bank-a", "h-fail"), Journey.ISSUE,
                "h-fail", debit("h-fail", DecisionMode.AUTOMATIC));
        awaitPending(stub, null, "awaitBureauReceipt");
        event(stub, PartnerEvent.BUREAU_ACCEPTED, "submitToBureau-1");
        event(stub, PartnerEvent.QC_FAILED, "submitToBureau-1");
        event(stub, PartnerEvent.BUREAU_ACCEPTED, "submitToBureau-2");
        event(stub, PartnerEvent.CARD_PRODUCED, "submitToBureau-2");
        event(stub, PartnerEvent.DISPATCHED, "dispatchCard-1");
        event(stub, PartnerEvent.DELIVERY_FAILED, "dispatchCard-1");
        event(stub, PartnerEvent.DISPATCHED, "handleFailedDelivery-2");
        event(stub, PartnerEvent.RETURNED, "handleFailedDelivery-2");
        assertEquals("DELIVERY_FAILED", stub.getResult(WorkflowOutcome.class).reasonCode());
        verify(WorkflowTypes.cardWorkflowId("bank-a", "h-fail"), "issue-remake-redispatch-destroyed");
    }

    @Test
    void rejectionHistoryIsCleanAndReplays() throws Exception {
        WorkflowStub stub = start(WorkflowTypes.PHYSICAL_CARD, WorkflowTypes.cardWorkflowId("bank-a", "h-reject"), Journey.ISSUE,
                "h-reject", debit("h-reject", DecisionMode.ASK));
        awaitPending(stub, ReviewKind.KYC_REVIEW, null);
        stub.startUpdate(UpdateOptions.newBuilder(Object.class).setUpdateName(WorkflowTypes.REVIEW_UPDATE)
                .setUpdateId("u-" + nextId()).setWaitForStage(WorkflowUpdateStage.COMPLETED).build(),
                new ReviewDecision(ReviewAction.REJECT, "tester", Actor.OPERATOR, "KYC_INCOMPLETE", null, null, null)).getResult();
        assertEquals(CardStatus.REJECTED, stub.getResult(WorkflowOutcome.class).status());
        verify(WorkflowTypes.cardWorkflowId("bank-a", "h-reject"), "issue-rejected");
    }

    /** A debit card nobody activates: reminders, the deadline timer, then blocked (A6). */
    @Test
    void notActivatedHistoryIsCleanAndReplays() throws Exception {
        WorkflowStub stub = start(WorkflowTypes.PHYSICAL_CARD, WorkflowTypes.cardWorkflowId("bank-a", "h-late"), Journey.ISSUE,
                "h-late", debit("h-late", DecisionMode.AUTOMATIC));
        awaitPending(stub, null, "awaitBureauReceipt");
        event(stub, PartnerEvent.BUREAU_ACCEPTED, "submitToBureau-1");
        event(stub, PartnerEvent.CARD_PRODUCED, "submitToBureau-1");
        event(stub, PartnerEvent.DISPATCHED, "dispatchCard-1");
        event(stub, PartnerEvent.DELIVERED, "dispatchCard-1");
        awaitPending(stub, ReviewKind.ACTIVATION, null);
        assertEquals(CardStatus.BLOCKED, stub.getResult(WorkflowOutcome.class).status());
        verify(WorkflowTypes.cardWorkflowId("bank-a", "h-late"), "issue-not-activated");
    }

    private static PhysicalCardRequest debit(String id, DecisionMode mode) {
        return new PhysicalCardRequest(id, "bank-a", CardType.PHYSICAL, FundingType.DEBIT, "PHYSICAL_DEBIT_STANDARD", "customer-1",
                "account-1", "APP", null, "name-1", "address-1", "COURIER", null, null, "TERMS_V1", "CONSENT_V1", 1_700_000_000_000L,
                List.of(), mode, 0, POLICY);
    }

    /** Histories exported earlier still replay against today's code: no change broke a run in flight. */
    @Test
    void checkedInHistoriesStillReplay() throws Exception {
        if (!Files.isDirectory(FIXTURES)) {
            return;
        }
        List<Path> files;
        try (Stream<Path> listing = Files.list(FIXTURES)) {
            files = listing.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        }
        assertFalse(files.isEmpty(), "No checked-in histories under " + FIXTURES);
        for (Path file : files) {
            WorkflowExecutionHistory history = WorkflowExecutionHistory.fromJson(Files.readString(file));
            WorkflowReplayer.replayWorkflowExecution(history, IMPLEMENTATIONS[0], others());
        }
    }

    // ---------- helpers ----------

    /**
     * IDs made of letters. A random UUID can form a dash-separated run of 13 or more digits that passes
     * Luhn by chance, which the scanner would rightly flag.
     */
    private String nextId() {
        int n = ids.incrementAndGet();
        StringBuilder id = new StringBuilder();
        do {
            id.append((char) ('a' + n % 26));
            n /= 26;
        } while (n > 0);
        return id.toString();
    }

    private void verify(String workflowId, String fixture) throws Exception {
        WorkflowExecutionHistory history = env.getWorkflowClient().fetchHistory(workflowId);
        String text = history.getHistory().toString();
        assertTrue(CardNumberScanner.findCardNumbers(text).isEmpty(),
                () -> "card number in " + workflowId + ": " + CardNumberScanner.contexts(text));
        partners.pans().forEach(pan -> assertFalse(text.contains(pan)));
        WorkflowReplayer.replayWorkflowExecution(history, IMPLEMENTATIONS[0], others());
        if (Boolean.getBoolean("histories.export")) {
            Files.createDirectories(FIXTURES);
            Files.writeString(FIXTURES.resolve(fixture + ".json"), history.toJson(true));
        }
    }

    @SuppressWarnings("unchecked")
    private static Class<?>[] others() {
        Class<?>[] rest = new Class<?>[IMPLEMENTATIONS.length - 1];
        System.arraycopy(IMPLEMENTATIONS, 1, rest, 0, rest.length);
        return rest;
    }

    private static CardChangeRequest change(String id, Journey journey, String oldCardId, String reason) {
        return new CardChangeRequest(id, "bank-a", journey, oldCardId, reason, true, "address-1", false, "COURIER", "CONSENT_V1",
                1_700_000_000_000L, "APP", null, null, null, DecisionMode.AUTOMATIC, 0, POLICY);
    }

    private WorkflowStub start(String type, String workflowId, Journey journey, String requestId, Object input) {
        WorkflowStub stub = env.getWorkflowClient().newUntypedWorkflowStub(type, WorkflowOptions.newBuilder()
                .setWorkflowId(workflowId).setTaskQueue(QUEUE)
                .setTypedSearchAttributes(CardSearchAttributes.journey("bank-a", requestId, journey.name(), "customer-1", null))
                .build());
        stub.start(input);
        return stub;
    }

    private void fulfil(WorkflowStub stub, boolean pin) {
        awaitPending(stub, null, "awaitBureauReceipt");
        event(stub, PartnerEvent.BUREAU_ACCEPTED, "submitToBureau-1");
        event(stub, PartnerEvent.CARD_PRODUCED, "submitToBureau-1");
        event(stub, PartnerEvent.DISPATCHED, "dispatchCard-1");
        event(stub, PartnerEvent.DELIVERED, "dispatchCard-1");
        decide(stub, ReviewKind.ACTIVATION, ReviewAction.START, Actor.CUSTOMER);
        decide(stub, ReviewKind.OTP_ENTRY, ReviewAction.OTP_VERIFIED, Actor.SYSTEM);
        if (pin) {
            decide(stub, ReviewKind.PIN_ENTRY, ReviewAction.PIN_SET, Actor.CUSTOMER);
        }
        decide(stub, ReviewKind.CONTROLS, ReviewAction.SKIP, Actor.CUSTOMER);
    }

    private void event(WorkflowStub stub, String type, String ref) {
        stub.signal(WorkflowTypes.PARTNER_EVENT_SIGNAL, new PartnerEvent("evt-" + nextId(), "TEST", type, null, ref, null));
    }

    private void decide(WorkflowStub stub, ReviewKind kind, ReviewAction action, Actor role) {
        awaitPending(stub, kind, null);
        stub.startUpdate(UpdateOptions.newBuilder(Object.class).setUpdateName(WorkflowTypes.REVIEW_UPDATE)
                .setUpdateId("u-" + nextId()).setWaitForStage(WorkflowUpdateStage.COMPLETED).build(),
                new ReviewDecision(action, role == Actor.SYSTEM ? "otp-service" : "tester", role, null, null, null, null)).getResult();
    }

    /** Waits in real time for a decision of this kind, or for a step to start waiting. */
    private void awaitPending(WorkflowStub stub, ReviewKind kind, String waitingStep) {
        long until = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < until) {
            CardProgress p = stub.query(WorkflowTypes.PROGRESS_QUERY, CardProgress.class);
            if (kind != null && p.pendingReview() != null && p.pendingReview().kind() == kind) {
                return;
            }
            if (waitingStep != null && p.steps().stream().anyMatch(s -> s.name().equals(waitingStep) && s.state().name().equals("WAITING"))) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        throw new AssertionError("Never reached " + (kind != null ? kind : waitingStep));
    }
}
