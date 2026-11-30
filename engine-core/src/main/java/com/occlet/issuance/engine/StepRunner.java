package com.occlet.issuance.engine;

import com.occlet.issuance.contracts.Actor;
import com.occlet.issuance.contracts.CancelOutcome;
import com.occlet.issuance.contracts.CancelRequest;
import com.occlet.issuance.contracts.CardProgress;
import com.occlet.issuance.contracts.CardRef;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewItem;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.contracts.ReviewOutcome;
import com.occlet.issuance.contracts.StepRecord;
import com.occlet.issuance.contracts.StepState;
import com.occlet.issuance.contracts.WorkflowOutcome;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.failure.TemporalFailure;
import io.temporal.failure.TimeoutFailure;
import io.temporal.workflow.Functions;
import io.temporal.workflow.Saga;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Generic step model used from inside workflow code. The workflow still spells out its sequence.
 * This class handles progress records, status moves, search attributes, the saga, parking for a
 * decision, and cancellation.
 *
 * <p>Two modes. The virtual flow uses {@link #StepRunner(List)}, and behaves exactly as it did before
 * physical cards, so its histories still replay. Physical journeys use {@link #forJourney}, which adds
 * a request status separate from the card status, spec step IDs and stages, a pending-actor search
 * attribute, stricter decision rules (role, reason code, separation of duties) and a demo pace.
 */
public final class StepRunner {
    private final List<Entry> steps = new ArrayList<>();
    private final Map<String, PlannedStep> plan = new LinkedHashMap<>();
    private final Map<String, String> facts = new LinkedHashMap<>();
    private final Saga saga = new Saga(new Saga.Options.Builder().setContinueWithError(true).build());
    private final boolean journeyMode;
    private final Journey journey;
    private CardStatus status = CardStatus.REQUESTED;
    private RequestStatus requestStatus;
    private String reasonCode;
    private CardRef card;
    private boolean compensationFailed;
    private boolean finished;
    private boolean pointOfNoReturn;
    private boolean cancelRequested;
    private ReviewItem pendingReview;
    private ReviewDecision decision;
    private String raisedBy;
    private int paceSeconds;
    private Supplier<Stop> interruption = () -> null;

    /** Ends the normal sequence early: compensate, then finish with this status and reason. */
    public static final class Stop extends RuntimeException {
        private final CardStatus status;
        private final String reason;
        private final RequestStatus requestStatus;

        public Stop(CardStatus status, String reason) {
            this(status, reason, null);
        }

        public Stop(CardStatus status, String reason, RequestStatus requestStatus) {
            super(reason, null, false, false);
            this.status = status;
            this.reason = reason;
            this.requestStatus = requestStatus;
        }

        public CardStatus status() {
            return status;
        }

        public String reason() {
            return reason;
        }
    }

    private static final class Entry {
        final String name;
        StepState state;
        String error;
        Long startedAt;
        Long finishedAt;
        String specId;
        String stage;
        String parent;
        Integer attempt;
        String waitingOn;
        String note;

        Entry(String name, StepState state) {
            this.name = name;
            this.state = state;
        }

        StepRecord record() {
            return new StepRecord(name, state, error, startedAt, finishedAt, specId, stage, parent, attempt, waitingOn, note);
        }
    }

    public StepRunner(List<String> plannedSteps) {
        this.journeyMode = false;
        this.journey = null;
        plannedSteps.forEach(name -> steps.add(new Entry(name, StepState.PENDING)));
    }

    private StepRunner(Journey journey, List<PlannedStep> plannedSteps) {
        this.journeyMode = true;
        this.journey = journey;
        this.requestStatus = RequestStatus.RECEIVED;
        for (PlannedStep step : plannedSteps) {
            plan.put(step.name(), step);
            Entry entry = new Entry(step.name(), StepState.PENDING);
            entry.specId = step.specId();
            entry.stage = step.stage();
            entry.parent = step.parentSpecId();
            steps.add(entry);
        }
    }

    /** A physical journey or case: request status, spec IDs, stricter decisions (see class comment). */
    public static StepRunner forJourney(Journey journey, List<PlannedStep> plannedSteps) {
        return new StepRunner(journey, plannedSteps);
    }

    // ---------- configuration (journey mode) ----------

    /** The person who raised a staff-assisted request. They may not approve it (separation of duties). */
    public void setRaisedBy(String raisedBy) {
        this.raisedBy = raisedBy == null || raisedBy.isBlank() ? null : raisedBy;
    }

    /** Demo pace from workflow input: a durable timer before each automatic step. */
    public void setPaceSeconds(Integer seconds) {
        this.paceSeconds = seconds == null ? 0 : Math.max(0, Math.min(seconds, 10));
    }

    /**
     * Something outside the step sequence that should end it, such as a recovery case superseding this
     * journey. Every wait also wakes when this returns a Stop, and the Stop is thrown from the wait.
     */
    public void setInterruption(Supplier<Stop> interruption) {
        this.interruption = interruption;
    }

    // ---------- running steps ----------

    public void run(String step, CardStatus statusAfter, Functions.Proc action) {
        call(step, statusAfter, () -> {
            action.apply();
            return null;
        });
    }

    public <T> T call(String step, CardStatus statusAfter, Functions.Func<T> action) {
        long startedAt = Workflow.currentTimeMillis();
        Entry entry = entry(step);
        entry.state = StepState.RUNNING;
        entry.error = null;
        entry.startedAt = startedAt;
        entry.finishedAt = null;
        if (journeyMode) {
            entry.waitingOn = "SYSTEM";
        }
        try {
            T result = action.apply();
            entry.state = StepState.DONE;
            entry.finishedAt = Workflow.currentTimeMillis();
            entry.waitingOn = null;
            if (statusAfter != null) {
                moveTo(statusAfter);
            }
            return result;
        } catch (TemporalFailure failure) {
            entry.state = StepState.FAILED;
            entry.error = errorCode(failure);
            entry.finishedAt = Workflow.currentTimeMillis();
            entry.waitingOn = null;
            throw failure;
        }
    }

    /**
     * Like {@link #call}, but a technical failure that outlasts its retries parks the request for an
     * operator instead of failing it. RETRY runs the step again with the same idempotency key.
     * CANCEL compensates and ends the request. Business failures are still thrown.
     */
    public <T> T callOrPark(String step, CardStatus statusAfter, Functions.Func<T> action) {
        while (true) {
            try {
                return call(step, statusAfter, action);
            } catch (ActivityFailure failure) {
                if (isBusiness(failure)) {
                    throw failure;
                }
                ReviewAction action2 = park(ReviewKind.RETRIES_EXHAUSTED, step, ErrorTypes.RETRIES_EXHAUSTED, () -> false);
                if (action2 == ReviewAction.CANCEL) {
                    throw new Stop(CardStatus.CANCELLED, ErrorTypes.CANCELLED_BY_OPERATOR, RequestStatus.CANCELLED);
                }
            }
        }
    }

    public void runOrPark(String step, CardStatus statusAfter, Functions.Proc action) {
        callOrPark(step, statusAfter, () -> {
            action.apply();
            return null;
        });
    }

    /** An automatic step on a physical journey: demo pace, cancel check, then run or park. */
    public <T> T auto(String step, CardStatus statusAfter, Functions.Func<T> action) {
        throwIfCancelRequested();
        throwIfInterrupted();
        pace();
        return callOrPark(step, statusAfter, action);
    }

    public void autoRun(String step, CardStatus statusAfter, Functions.Proc action) {
        auto(step, statusAfter, () -> {
            action.apply();
            return null;
        });
    }

    /** A failed best-effort step is recorded but never fails the workflow or triggers compensation. */
    public void runBestEffort(String step, Functions.Proc action) {
        try {
            run(step, null, action);
        } catch (ActivityFailure ignored) {
            Workflow.getLogger(StepRunner.class).warn("Best-effort step failed: {}", step);
        }
    }

    /**
     * Waits for a condition, such as a callback signal, up to a timeout. Returns false if the timer
     * won, so the caller can escalate. A cancel request ends the wait.
     */
    public boolean waitFor(String step, Duration timeout, Supplier<Boolean> condition) {
        return waitFor(step, timeout, condition, null);
    }

    /** As {@link #waitFor(String, Duration, Supplier)}, recording who the step waits for. */
    public boolean waitFor(String step, Duration timeout, Supplier<Boolean> condition, String waitingOn) {
        Entry entry = entry(step);
        // Journey steps that wait more than once (a redispatch, say) keep their first start time.
        long startedAt = !journeyMode || entry.state == StepState.PENDING || entry.startedAt == null
                ? Workflow.currentTimeMillis() : entry.startedAt;
        entry.state = StepState.WAITING;
        entry.startedAt = startedAt;
        entry.finishedAt = null;
        entry.error = null;
        entry.waitingOn = waitingOn;
        boolean met = Workflow.await(timeout, () -> condition.get() || cancelRequested || interruption.get() != null);
        throwIfCancelRequested();
        throwIfInterrupted();
        if (met) {
            entry.state = StepState.DONE;
            entry.finishedAt = Workflow.currentTimeMillis();
            entry.waitingOn = null;
        }
        return met;
    }

    /** Puts a step into WAITING without blocking, for a step that is watched while others run. */
    public void watching(String step, String waitingOn) {
        Entry entry = entry(step);
        entry.state = StepState.WAITING;
        entry.startedAt = Workflow.currentTimeMillis();
        entry.finishedAt = null;
        entry.waitingOn = waitingOn;
    }

    public void markDone(String step) {
        Entry entry = entry(step);
        entry.state = StepState.DONE;
        entry.finishedAt = Workflow.currentTimeMillis();
        entry.waitingOn = null;
        if (entry.startedAt == null && journeyMode) {
            entry.startedAt = entry.finishedAt;
        }
    }

    /** Marks a step done with a short note, for steps recorded from submitted data. */
    public void recordDone(String step, String note) {
        markDone(step);
        note(step, note);
    }

    /** Not applicable to this request. */
    public void skip(String step, String note) {
        Entry entry = entry(step);
        entry.state = StepState.SKIPPED;
        entry.finishedAt = Workflow.currentTimeMillis();
        entry.startedAt = entry.startedAt == null ? entry.finishedAt : entry.startedAt;
        entry.waitingOn = null;
        entry.note = note;
    }

    public void fail(String step, String code) {
        Entry entry = entry(step);
        entry.state = StepState.FAILED;
        entry.error = code;
        entry.finishedAt = Workflow.currentTimeMillis();
        entry.waitingOn = null;
    }

    /** A short code or reference shown next to the step. Never free text from a person. */
    public void note(String step, String note) {
        entry(step).note = note;
    }

    public void attempt(String step, int attempt) {
        entry(step).attempt = attempt;
    }

    public void running(String step) {
        Entry entry = entry(step);
        if (entry.state != StepState.RUNNING) {
            entry.state = StepState.RUNNING;
            entry.startedAt = entry.startedAt == null ? Workflow.currentTimeMillis() : entry.startedAt;
            entry.finishedAt = null;
        }
    }

    /** A small, safe value shown with the request, such as a tracking reference. */
    public void fact(String key, String value) {
        if (value == null) {
            facts.remove(key);
        } else {
            facts.put(key, value);
        }
    }

    public String fact(String key) {
        return facts.get(key);
    }

    public void pace() {
        if (paceSeconds > 0) {
            Workflow.sleep(Duration.ofSeconds(paceSeconds));
        }
    }

    // ---------- decisions ----------

    /**
     * Parks the request until an operator decides, a cancel request arrives, or the given condition
     * becomes true on its own (for example a late callback). Card status shows UNDER_REVIEW meanwhile
     * in the virtual flow; physical journeys show it in the request status instead.
     *
     * @return the operator's action, or APPROVE when the condition resolved it
     */
    public ReviewAction park(ReviewKind kind, String step, String reason, Supplier<Boolean> resolvedWithoutOperator) {
        if (journeyMode) {
            ReviewDecision made = decide(kind, step, reason, null, kind.actions(), null, resolvedWithoutOperator);
            return made == null ? ReviewAction.APPROVE : made.action();
        }
        CardStatus before = status;
        Entry entry = entry(step);
        entry.state = StepState.PARKED;
        entry.error = reason;
        entry.finishedAt = null;
        pendingReview = new ReviewItem(kind, step, reason, Workflow.currentTimeMillis());
        decision = null;
        moveTo(CardStatus.UNDER_REVIEW);

        Workflow.await(() -> decision != null || cancelRequested || resolvedWithoutOperator.get());

        ReviewDecision made = decision;
        pendingReview = null;
        decision = null;
        if (made == null && cancelRequested) {
            throw new Stop(CardStatus.CANCELLED, ErrorTypes.CANCELLED_BY_REQUEST);
        }
        moveTo(before);
        return made == null ? ReviewAction.APPROVE : made.action();
    }

    /**
     * Journey mode: parks for a decision from the kind's actor and returns the whole decision (limit,
     * reason code, controls). Returns null if the timeout passed first (a null timeout waits forever).
     */
    public ReviewDecision decide(ReviewKind kind, String step, String reason, String recommendation,
            List<ReviewAction> allowed, Duration timeout) {
        return decide(kind, step, reason, recommendation, allowed, timeout, () -> false);
    }

    private ReviewDecision decide(ReviewKind kind, String step, String reason, String recommendation,
            List<ReviewAction> allowed, Duration timeout, Supplier<Boolean> resolvedWithoutDecision) {
        throwIfCancelRequested();
        throwIfInterrupted();
        RequestStatus before = requestStatus;
        Entry entry = entry(step);
        entry.state = StepState.PARKED;
        entry.error = null;
        entry.finishedAt = null;
        entry.startedAt = entry.startedAt == null ? Workflow.currentTimeMillis() : entry.startedAt;
        entry.waitingOn = kind.actor() == Actor.OPERATOR ? "OPERATOR" : "CUSTOMER";
        long now = Workflow.currentTimeMillis();
        pendingReview = new ReviewItem(kind, step, reason, now, kind.actor(), List.copyOf(allowed), recommendation,
                kind.rejectReasons(), timeout == null ? null : now + timeout.toMillis());
        decision = null;
        setRequestStatus(kind.actor() == Actor.OPERATOR ? RequestStatus.IN_REVIEW : RequestStatus.PENDING_CUSTOMER);
        upsertPendingActor(kind.actor() == Actor.OPERATOR ? "OPERATOR" : "CUSTOMER");

        Supplier<Boolean> done = () -> decision != null || cancelRequested || interruption.get() != null
                || resolvedWithoutDecision.get();
        if (timeout == null) {
            Workflow.await(done);
        } else {
            Workflow.await(timeout, done);
        }

        ReviewDecision made = decision;
        pendingReview = null;
        decision = null;
        upsertPendingActor(CardSearchAttributes.NOBODY);
        setRequestStatus(before);
        if (made == null) {
            throwIfCancelRequested();
            throwIfInterrupted();
        }
        entry.waitingOn = null;
        entry.state = StepState.RUNNING;
        if (made != null) {
            entry.note = made.action().name();
        }
        return made;
    }

    /** Update validator: rejects a decision before it enters history. Must not change state. */
    public void validateDecision(ReviewDecision request) {
        if (finished) {
            throw reject(ErrorTypes.ALREADY_FINISHED);
        }
        if (pendingReview == null || decision != null) {
            throw reject(ErrorTypes.NO_REVIEW_PENDING);
        }
        if (request == null || request.action() == null || request.reviewer() == null || request.reviewer().isBlank()) {
            throw reject(ErrorTypes.INVALID_REQUEST);
        }
        if (!journeyMode) {
            if (!pendingReview.kind().allows(request.action())) {
                throw reject(ErrorTypes.ACTION_NOT_ALLOWED);
            }
            return;
        }
        if (!pendingReview.allowedActions().contains(request.action())) {
            throw reject(ErrorTypes.ACTION_NOT_ALLOWED);
        }
        if (pendingReview.actor() != request.effectiveRole()) {
            throw reject(ErrorTypes.ROLE_NOT_ALLOWED);
        }
        if (request.action() == ReviewAction.REJECT && !pendingReview.rejectReasons().isEmpty()
                && (request.reasonCode() == null || !pendingReview.rejectReasons().contains(request.reasonCode()))) {
            throw reject(ErrorTypes.REASON_REQUIRED);
        }
        if (request.action() == ReviewAction.OFFER_LOWER_LIMIT && (request.limitMinor() == null || request.limitMinor() <= 0)) {
            throw reject(ErrorTypes.LIMIT_REQUIRED);
        }
        if (request.action().approves() && raisedBy != null && raisedBy.equalsIgnoreCase(request.reviewer())) {
            throw reject(ErrorTypes.SELF_APPROVAL_NOT_ALLOWED);
        }
    }

    public ReviewOutcome decide(ReviewDecision request) {
        ReviewKind kind = pendingReview.kind();
        decision = request;
        return new ReviewOutcome(kind, request.action());
    }

    // ---------- cancellation ----------

    /** Update validator: a request can be cancelled only before its point of no return. */
    public void validateCancel(CancelRequest request) {
        if (finished) {
            throw reject(ErrorTypes.ALREADY_FINISHED);
        }
        if (pointOfNoReturn) {
            throw reject(ErrorTypes.CANNOT_CANCEL);
        }
    }

    public CancelOutcome requestCancel(CancelRequest request) {
        cancelRequested = true;
        return new CancelOutcome(true);
    }

    /** Called between steps. An accepted cancel always takes effect, even if it raced a step. */
    public void throwIfCancelRequested() {
        if (cancelRequested) {
            throw new Stop(CardStatus.CANCELLED, ErrorTypes.CANCELLED_BY_REQUEST, RequestStatus.CANCELLED);
        }
    }

    public void throwIfInterrupted() {
        Stop stop = interruption.get();
        if (stop != null) {
            throw stop;
        }
    }

    public void markPointOfNoReturn() {
        pointOfNoReturn = true;
    }

    public boolean pastPointOfNoReturn() {
        return pointOfNoReturn;
    }

    // ---------- saga ----------

    /**
     * Register before calling the step (amendment A3). A call that timed out may still have taken
     * effect, so compensations must tolerate a step that never completed.
     */
    public void compensateWith(String compensationStep, Functions.Proc compensation) {
        saga.addCompensation(() -> {
            long startedAt = Workflow.currentTimeMillis();
            Entry entry = new Entry(compensationStep, StepState.COMPENSATING);
            entry.startedAt = startedAt;
            if (journeyMode) {
                entry.stage = "UNDO";
            }
            steps.add(entry);
            try {
                compensation.apply();
                entry.state = StepState.COMPENSATED;
                entry.finishedAt = Workflow.currentTimeMillis();
            } catch (ActivityFailure failure) {
                entry.state = StepState.FAILED;
                entry.error = errorCode(failure);
                entry.finishedAt = Workflow.currentTimeMillis();
                // With continueWithError, Saga.compensate() does not report this failure itself.
                compensationFailed = true;
                throw failure;
            }
        });
    }

    /** Runs compensations in reverse order, then ends according to the failure class. */
    public WorkflowOutcome compensateAndEnd(ActivityFailure failure) {
        return isBusiness(failure)
                ? compensateAndEnd(new Stop(CardStatus.REJECTED, errorCode(failure), RequestStatus.REJECTED))
                : compensateAndEnd(new Stop(CardStatus.CANCELLED, ErrorTypes.RETRIES_EXHAUSTED, RequestStatus.CANCELLED));
    }

    public WorkflowOutcome compensateAndEnd(Stop stop) {
        try {
            saga.compensate();
        } catch (Saga.CompensationException e) {
            compensationFailed = true;
        }
        if (compensationFailed) {
            return end(CardStatus.UNDER_REVIEW, ErrorTypes.COMPENSATION_FAILED, RequestStatus.IN_REVIEW);
        }
        return end(stop.status, stop.reason, stop.requestStatus);
    }

    // ---------- state ----------

    public void recordCard(CardRef created) {
        card = created;
        Workflow.upsertTypedSearchAttributes(CardSearchAttributes.CARD_ID.valueSet(created.cardId()));
    }

    public CardRef card() {
        return card;
    }

    public CardStatus status() {
        return status;
    }

    public void moveTo(CardStatus next) {
        if (next != status) {
            status = next;
            Workflow.upsertTypedSearchAttributes(CardSearchAttributes.CARD_STATUS.valueSet(next.name()));
        }
    }

    public void setRequestStatus(RequestStatus next) {
        if (journeyMode) {
            requestStatus = next;
        }
    }

    public RequestStatus requestStatus() {
        return requestStatus;
    }

    public WorkflowOutcome end(CardStatus finalStatus, String reason) {
        return end(finalStatus, reason, null);
    }

    public WorkflowOutcome end(CardStatus finalStatus, String reason, RequestStatus finalRequestStatus) {
        moveTo(finalStatus);
        reasonCode = reason;
        finished = true;
        if (journeyMode) {
            requestStatus = finalRequestStatus != null ? finalRequestStatus : switch (finalStatus) {
                case REJECTED -> RequestStatus.REJECTED;
                case CANCELLED -> RequestStatus.CANCELLED;
                default -> RequestStatus.COMPLETED;
            };
            pendingReview = null;
            // A wait or decision cut short by the end stays visible as stopped, not as still waiting.
            for (Entry entry : steps) {
                if (entry.state == StepState.PARKED || entry.state == StepState.WAITING) {
                    entry.waitingOn = null;
                }
            }
        }
        return new WorkflowOutcome(status, reasonCode, card);
    }

    public boolean finished() {
        return finished;
    }

    public CardProgress progress() {
        List<StepRecord> records = new ArrayList<>(steps.size());
        steps.forEach(entry -> records.add(entry.record()));
        if (!journeyMode) {
            return new CardProgress(status, reasonCode, card, List.copyOf(records), pendingReview, finished);
        }
        return new CardProgress(status, reasonCode, card, List.copyOf(records), pendingReview, finished,
                requestStatus, journey, Map.copyOf(facts));
    }

    private void upsertPendingActor(String actor) {
        Workflow.upsertTypedSearchAttributes(CardSearchAttributes.PENDING_ACTOR.valueSet(actor));
    }

    private Entry entry(String name) {
        for (Entry entry : steps) {
            if (entry.name.equals(name)) {
                return entry;
            }
        }
        Entry added = new Entry(name, StepState.PENDING);
        PlannedStep planned = plan.get(name);
        if (planned != null) {
            added.specId = planned.specId();
            added.stage = planned.stage();
            added.parent = planned.parentSpecId();
        }
        steps.add(added);
        return added;
    }

    private static boolean isBusiness(ActivityFailure failure) {
        return failure.getCause() instanceof ApplicationFailure application && application.isNonRetryable();
    }

    public static boolean isBusinessFailure(ActivityFailure failure) {
        return isBusiness(failure);
    }

    public static String businessCode(ActivityFailure failure) {
        return errorCode(failure);
    }

    private static ApplicationFailure reject(String code) {
        return ApplicationFailure.newNonRetryableFailure(code, code);
    }

    private static String errorCode(TemporalFailure failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof ApplicationFailure application) {
            return application.getType();
        }
        return cause instanceof TimeoutFailure ? ErrorTypes.TIMEOUT : ErrorTypes.TECHNICAL;
    }
}
