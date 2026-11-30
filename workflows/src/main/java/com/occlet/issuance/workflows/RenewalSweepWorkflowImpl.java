package com.occlet.issuance.workflows;

import com.occlet.issuance.activities.api.PhysicalCardActivities;
import com.occlet.issuance.activities.api.StepCommand;
import com.occlet.issuance.activities.api.RequestScope;
import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.CardInfo;
import com.occlet.issuance.contracts.CardProgress;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.ExpiringPage;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.JourneyPolicy;
import com.occlet.issuance.contracts.RenewalSweepRequest;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.WorkflowTypes;
import com.occlet.issuance.engine.CardSearchAttributes;
import com.occlet.issuance.engine.RetryProfile;
import com.occlet.issuance.engine.StepRunner;
import io.temporal.api.enums.v1.ParentClosePolicy;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.failure.ChildWorkflowFailure;
import io.temporal.workflow.Async;
import io.temporal.workflow.ChildWorkflowOptions;
import io.temporal.workflow.Workflow;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Pages through expiring cards and starts one {@link CardRenewalWorkflow} per card, as children that
 * keep running after the check closes (parent close policy ABANDON). The renewal request ID comes from
 * the card and its expiry month, so a second check never renews a card twice. After each page the
 * check continues as new, so its history stays small however many cards there are.
 */
public class RenewalSweepWorkflowImpl implements RenewalSweepWorkflow {
    static final int PAGE_SIZE = 25;
    private static final DateTimeFormatter YEAR_MONTH = DateTimeFormatter.ofPattern("yyMM").withZone(ZoneOffset.UTC);

    private final PhysicalCardActivities reads =
            Workflow.newActivityStub(PhysicalCardActivities.class, RetryProfile.FAST_READ.options());
    private StepRunner steps = StepRunner.forJourney(Journey.RENEWAL_SWEEP, JourneyPlans.sweep());

    @Override
    public CardProgress sweep(RenewalSweepRequest request) {
        steps = StepRunner.forJourney(Journey.RENEWAL_SWEEP, JourneyPlans.sweep());
        steps.markPointOfNoReturn();
        JourneyPolicy policy = request.policy() == null ? JourneyPolicy.defaults() : request.policy().resolved();
        RequestScope scope = new RequestScope(request.tenantId(), request.runId());
        int found = request.foundSoFar() == null ? 0 : request.foundSoFar();
        int started = request.startedSoFar() == null ? 0 : request.startedSoFar();
        steps.setRequestStatus(RequestStatus.IN_CHECKS);
        steps.fact("leadSeconds", String.valueOf(policy.renewalLeadSeconds()));

        String after = request.afterCardId();
        ExpiringPage page = steps.call("findExpiringCards", null, () -> reads.findExpiringCards(
                StepCommand.of(scope, "findExpiringCards-" + (after == null ? "start" : after))
                        .with("leadSeconds", policy.renewalLeadSeconds()).with("after", after).with("pageSize", PAGE_SIZE)));
        found += page.cards().size();
        steps.note("findExpiringCards", "FOUND_" + found);

        steps.running("startRenewals");
        List<String> requests = new ArrayList<>();
        for (CardInfo card : page.cards()) {
            String requestId = "rn-" + card.cardId() + "-" + YEAR_MONTH.format(Instant.ofEpochMilli(card.expiresAtMillis()));
            if (startRenewal(request, card, requestId)) {
                started++;
                requests.add(requestId);
            }
        }
        steps.fact("found", String.valueOf(found));
        steps.fact("started", String.valueOf(started));
        steps.fact("alreadyRenewing", String.valueOf(found - started));
        if (!requests.isEmpty()) {
            steps.fact("renewalRequests", String.join(",", requests));
        }

        if (page.nextCursor() != null) {
            Workflow.continueAsNew(new RenewalSweepRequest(request.tenantId(), request.runId(), request.decisionMode(),
                    request.demoPaceSeconds(), request.policy(), page.nextCursor(), found, started));
        }
        steps.recordDone("startRenewals", "STARTED_" + started);
        steps.end(CardStatus.REQUESTED, null, RequestStatus.COMPLETED);
        return steps.progress();
    }

    private boolean startRenewal(RenewalSweepRequest request, CardInfo card, String requestId) {
        ChildWorkflowOptions options = ChildWorkflowOptions.newBuilder()
                .setWorkflowId(WorkflowTypes.cardWorkflowId(request.tenantId(), requestId))
                .setParentClosePolicy(ParentClosePolicy.PARENT_CLOSE_POLICY_ABANDON)
                .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                .setTypedSearchAttributes(CardSearchAttributes.journey(request.tenantId(), requestId, Journey.RENEW.name(),
                        card.customerRef(), card.cardId()))
                .build();
        CardChangeRequest renewal = new CardChangeRequest(requestId, request.tenantId(), Journey.RENEW, card.cardId(), "EXPIRING",
                Boolean.TRUE, null, Boolean.FALSE, "COURIER", null, null, "BANK", null, null, request.runId(),
                request.decisionMode(), request.demoPaceSeconds(), request.policy());
        CardRenewalWorkflow child = Workflow.newChildWorkflowStub(CardRenewalWorkflow.class, options);
        try {
            Async.function(child::renew, renewal);
            Workflow.getWorkflowExecution(child).get();
            return true;
        } catch (ChildWorkflowFailure alreadyRenewing) {
            return false;
        }
    }

    @Override
    public CardProgress progress() {
        return steps.progress();
    }
}
