package com.occlet.issuance.workflows;

import com.occlet.issuance.activities.api.PhysicalCardActivities;
import com.occlet.issuance.activities.api.RequestScope;
import com.occlet.issuance.activities.api.StepCommand;
import com.occlet.issuance.contracts.Actor;
import com.occlet.issuance.contracts.CancelOutcome;
import com.occlet.issuance.contracts.CancelRequest;
import com.occlet.issuance.contracts.CardProgress;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.CardSuperseded;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.JourneyPolicy;
import com.occlet.issuance.contracts.PartnerEvent;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.contracts.ReviewOutcome;
import com.occlet.issuance.contracts.WorkflowOutcome;
import com.occlet.issuance.engine.PlannedStep;
import com.occlet.issuance.engine.RetryProfile;
import com.occlet.issuance.engine.StepRunner;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;

/**
 * What every physical journey shares: the step runner, the partner event inbox, the decision gate
 * (ask at every decision, or automatic), OTP verification, supersede handling, and activity stubs.
 * The concrete steps stay in each journey and in the shared stages (amendment A9).
 */
abstract class JourneySupport implements PhysicalJourney {
    private static final Logger LOG = Workflow.getLogger(JourneySupport.class);

    final PhysicalCardActivities reads = stub(RetryProfile.FAST_READ);
    final PhysicalCardActivities writes = stub(RetryProfile.WRITE_IDEMPOTENT);
    final PhysicalCardActivities undo = stub(RetryProfile.COMPENSATION);
    final PhysicalCardActivities bestEffort = stub(RetryProfile.BEST_EFFORT);
    final PhysicalCardActivities heartbeating = stub(RetryProfile.LONG_RUNNING_HEARTBEAT);

    StepRunner steps = StepRunner.forJourney(Journey.ISSUE, List.of());
    RequestScope scope;
    JourneyPolicy policy = JourneyPolicy.defaults();
    DecisionMode mode = DecisionMode.ASK;
    String customerRef;
    String cardId;
    boolean activated;

    // Insertion-ordered, so replay sees the same order every time. Events that arrive early wait here.
    private final List<PartnerEvent> inbox = new ArrayList<>();
    private final Set<String> seenEventIds = new LinkedHashSet<>();
    private final Set<String> usedEventIds = new LinkedHashSet<>();
    private CardSuperseded superseded;

    /** Ends a journey without compensation, for example a card blocked for not being activated in time. */
    static final class Finish extends RuntimeException {
        final CardStatus status;
        final String reason;
        final RequestStatus requestStatus;

        Finish(CardStatus status, String reason, RequestStatus requestStatus) {
            super(reason, null, false, false);
            this.status = status;
            this.reason = reason;
            this.requestStatus = requestStatus;
        }
    }

    void start(Journey journey, List<PlannedStep> plan, String tenantId, String requestId, JourneyPolicy input,
            DecisionMode decisionMode, Integer paceSeconds, String raisedBy, String customer) {
        steps = StepRunner.forJourney(journey, plan);
        scope = new RequestScope(tenantId, requestId);
        policy = input == null ? JourneyPolicy.defaults() : input.resolved();
        mode = decisionMode == null ? DecisionMode.ASK : decisionMode;
        customerRef = customer;
        steps.setRaisedBy(raisedBy);
        steps.setPaceSeconds(paceSeconds);
        steps.setInterruption(() -> superseded == null ? null : supersededStop());
        steps.fact("decisionMode", mode.name());
        steps.fact("reference", requestId);
        if (raisedBy != null && !raisedBy.isBlank()) {
            steps.fact("raisedBy", raisedBy);
        }
    }

    // ---------- commands ----------

    StepCommand cmd(String step) {
        StepCommand command = StepCommand.of(scope, step);
        return cardId == null ? command : command.card(cardId);
    }

    /** Writes a card status to the processor, which owns it, and mirrors it in progress. */
    void cardStatus(String step, CardStatus status) {
        writes.cardOperation(cmd(step + "-status").with("op", "STATUS").with("status", status.name()));
        steps.moveTo(status);
    }

    String cardOp(String step, String op) {
        return writes.cardOperation(cmd(step).with("op", op));
    }

    Duration seconds(int value) {
        return Duration.ofSeconds(Math.max(1, value));
    }

    // ---------- decisions ----------

    /**
     * A decision point. In AUTOMATIC mode a clean result passes without a person, and the step notes it.
     * Otherwise the request parks for the kind's actor, showing the partner's result as a recommendation.
     */
    ReviewDecision gate(ReviewKind kind, String step, String recommendation, boolean clean, ReviewAction autoAction) {
        if (mode == DecisionMode.AUTOMATIC && clean) {
            steps.note(step, "AUTO_" + autoAction.name());
            return new ReviewDecision(autoAction, "auto", Actor.SYSTEM, null, null, null, "AUTO");
        }
        return steps.decide(kind, step, null, recommendation, kind.actions(), null);
    }

    /** Ends the request as rejected, telling the customer the reason first (spec 17: reasons in writing). */
    RuntimeException reject(String step, String reasonCode) {
        steps.fail(step, reasonCode);
        steps.fact("rejectionReason", reasonCode);
        notifyCustomer("informDecision", "REQUEST_REJECTED");
        return new StepRunner.Stop(steps.status() == CardStatus.REQUESTED ? CardStatus.REJECTED : steps.status(), reasonCode,
                RequestStatus.REJECTED);
    }

    void notifyCustomer(String step, String template) {
        steps.runBestEffort(step, () -> bestEffort.notifyCustomer(cmd(step + "-" + template)
                .with("template", template).with("customerRef", customerRef)));
    }

    /**
     * Verifies the customer with a one-time password. The API checks the code and sends only the result,
     * so the code never enters history (amendment A18). Too many wrong codes lock it until an operator
     * resets it after stronger verification.
     */
    void verifyByOtp(String step) {
        int round = 1;
        writes.sendOtp(cmd(step + "-otp-" + round));
        steps.fact("otpAttemptsLeft", String.valueOf(policy.maxOtpAttempts()));
        while (true) {
            ReviewDecision result = steps.decide(ReviewKind.OTP_ENTRY, step, null, "OTP_SENT",
                    List.of(ReviewAction.OTP_VERIFIED, ReviewAction.OTP_WRONG), null);
            if (result.action() == ReviewAction.OTP_VERIFIED) {
                steps.fact("otpAttemptsLeft", null);
                steps.note(step, "OTP_VERIFIED");
                steps.markDone(step);
                return;
            }
            String left = result.note() == null ? "0" : result.note();
            steps.fact("otpAttemptsLeft", left);
            steps.attempt(step, policy.maxOtpAttempts() - Integer.parseInt(left));
            if (!"0".equals(left)) {
                continue;
            }
            steps.note(step, ErrorTypes.OTP_LOCKED);
            ReviewDecision unlock = steps.decide(ReviewKind.OTP_LOCKED, step, ErrorTypes.OTP_LOCKED, "VERIFY_STRONGLY",
                    ReviewKind.OTP_LOCKED.actions(), null);
            if (unlock.action() == ReviewAction.CANCEL) {
                throw new StepRunner.Stop(CardStatus.CLOSED, ErrorTypes.OTP_LOCKED, RequestStatus.CANCELLED);
            }
            round++;
            writes.resetOtp(cmd(step + "-otp-reset-" + round));
            writes.sendOtp(cmd(step + "-otp-" + round));
            steps.fact("otpAttemptsLeft", String.valueOf(policy.maxOtpAttempts()));
        }
    }

    // ---------- partner events ----------

    /**
     * Waits for one of the given events answering the given order. If the partner stays silent past the
     * wait, an operator chooses to keep waiting or cancel.
     */
    PartnerEvent awaitEvent(String step, String ref, Set<String> types, String waitingOn) {
        while (true) {
            PartnerEvent[] found = new PartnerEvent[1];
            boolean arrived = steps.waitFor(step, seconds(policy.partnerWaitSeconds()), () -> {
                found[0] = next(ref, types);
                return found[0] != null;
            }, waitingOn);
            if (arrived) {
                usedEventIds.add(found[0].eventId());
                steps.note(step, found[0].type());
                return found[0];
            }
            ReviewDecision decision = steps.decide(ReviewKind.RETRIES_EXHAUSTED, step, ErrorTypes.PARTNER_TIMEOUT,
                    waitingOn + "_SILENT", ReviewKind.RETRIES_EXHAUSTED.actions(), null);
            if (decision.action() == ReviewAction.CANCEL) {
                throw new StepRunner.Stop(steps.status(), ErrorTypes.CANCELLED_BY_OPERATOR, RequestStatus.CANCELLED);
            }
        }
    }

    /** Waits up to the timeout for an event about this card. Returns null if none came. */
    PartnerEvent awaitCardEvent(String step, Set<String> types, Duration timeout) {
        PartnerEvent[] found = new PartnerEvent[1];
        boolean arrived = steps.waitFor(step, timeout, () -> {
            found[0] = next(null, types);
            return found[0] != null;
        }, "CUSTOMER");
        if (!arrived) {
            return null;
        }
        usedEventIds.add(found[0].eventId());
        return found[0];
    }

    private PartnerEvent next(String ref, Set<String> types) {
        for (PartnerEvent event : inbox) {
            if (!usedEventIds.contains(event.eventId()) && types.contains(event.type())
                    && (ref == null || ref.equals(event.ref()))
                    && (cardId == null || event.cardId() == null || cardId.equals(event.cardId()))) {
                return event;
            }
        }
        return null;
    }

    // ---------- endings ----------

    private StepRunner.Stop supersededStop() {
        return new StepRunner.Stop(CardStatus.CLOSED, ErrorTypes.SUPERSEDED_BY_RECOVERY,
                activated ? RequestStatus.COMPLETED : RequestStatus.CANCELLED);
    }

    /**
     * Ends the journey after a stop. Before activation, the saga undoes what was created. After it, the
     * card exists and is the customer's, so a stop such as a supersede ends without undoing anything.
     */
    WorkflowOutcome endAfter(StepRunner.Stop stop) {
        if (activated) {
            return steps.end(stop.status() == CardStatus.CLOSED ? steps.status() : stop.status(), stop.reason(),
                    RequestStatus.COMPLETED);
        }
        return steps.compensateAndEnd(stop);
    }

    WorkflowOutcome endAfter(Finish finish) {
        return steps.end(finish.status, finish.reason, finish.requestStatus);
    }

    // ---------- handlers ----------

    @Override
    public CardProgress progress() {
        return steps.progress();
    }

    /** Duplicate events are ignored by event ID. Early events are kept until a wait wants them. */
    @Override
    public void partnerEvent(PartnerEvent event) {
        if (event == null || event.eventId() == null || !seenEventIds.add(event.eventId())) {
            LOG.info("Ignoring duplicate or empty partner event");
            return;
        }
        inbox.add(event);
    }

    @Override
    public void cardSuperseded(CardSuperseded notice) {
        if (notice != null && superseded == null && !steps.finished()) {
            superseded = notice;
            steps.fact("supersededBy", notice.caseId());
        }
    }

    @Override
    public void validateReview(ReviewDecision decision) {
        steps.validateDecision(decision);
    }

    @Override
    public ReviewOutcome review(ReviewDecision decision) {
        return steps.decide(decision);
    }

    @Override
    public void validateCancel(CancelRequest request) {
        steps.validateCancel(request);
    }

    @Override
    public CancelOutcome cancel(CancelRequest request) {
        return steps.requestCancel(request);
    }

    private static PhysicalCardActivities stub(RetryProfile profile) {
        return Workflow.newActivityStub(PhysicalCardActivities.class, profile.options());
    }
}
