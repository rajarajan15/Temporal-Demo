package com.occlet.issuance.api;

import static com.occlet.issuance.api.ApiResponses.TENANT_HEADER;
import static com.occlet.issuance.api.ApiResponses.error;
import static com.occlet.issuance.api.ApiResponses.isSafeReference;

import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.ProblemReason;
import com.occlet.issuance.contracts.RecoveryRequest;
import com.occlet.issuance.contracts.RenewalSweepRequest;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Journeys that start from an existing physical card: current card state, replacement, recovery cases
 * and the renewal check. Reissue keeps its existing path in {@link ReissueController}.
 */
@RestController
class CardJourneyController {
    private static final Set<String> REPLACEMENT_REASONS = Set.of("DAMAGED", "FAULTY");
    private static final Set<Integer> PACES = Set.of(0, 1, 3);

    private final WorkflowCalls calls;
    private final IssuanceProperties properties;
    private final JourneyStarter starter;
    private final PartnerClient partners;
    private final RenewalSchedules schedules;

    CardJourneyController(WorkflowCalls calls, IssuanceProperties properties, JourneyStarter starter, PartnerClient partners,
            RenewalSchedules schedules) {
        this.calls = calls;
        this.properties = properties;
        this.starter = starter;
        this.partners = partners;
        this.schedules = schedules;
    }

    record ReplacementBody(String reason, Boolean stillHeld, String addressRef, Boolean addressChanged, String deliveryMethod,
            Boolean consentGiven, String consentVersion, String raisedBy, DecisionMode decisionMode, Integer demoPaceSeconds) {}

    record ProblemBody(ProblemReason reason, String channel, DecisionMode decisionMode, Integer demoPaceSeconds) {}

    record RenewalBody(DecisionMode decisionMode, Integer demoPaceSeconds) {}

    // ---------- current card state (temporary: the processor owns it, amendment A17) ----------

    @GetMapping("/v1/cards/{cardId}")
    ResponseEntity<?> card(@RequestHeader(TENANT_HEADER) String tenant, @PathVariable String cardId) {
        if (!properties.isTenant(tenant) || !isSafeReference(cardId)) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        return read(() -> partners.card(tenant, cardId));
    }

    @GetMapping("/v1/cards")
    ResponseEntity<?> customerCards(@RequestHeader(TENANT_HEADER) String tenant, @RequestParam String customerRef) {
        if (!properties.isTenant(tenant) || !isSafeReference(customerRef)) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        return read(() -> Map.of("cards", partners.customerCards(tenant, customerRef)));
    }

    // ---------- replacement (P1 to P14) ----------

    @PostMapping("/v1/cards/{cardId}/replacement")
    ResponseEntity<?> replace(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestHeader("Idempotency-Key") String requestId,
            @PathVariable String cardId,
            @RequestBody ReplacementBody body) {
        if (!properties.isTenant(tenant)) {
            return error(HttpStatus.BAD_REQUEST, "UNKNOWN_TENANT");
        }
        if (!validKey(requestId) || !isSafeReference(cardId) || body.reason() == null || !REPLACEMENT_REASONS.contains(body.reason())
                || (body.addressRef() != null && !isSafeReference(body.addressRef()))
                || (body.raisedBy() != null && !isSafeReference(body.raisedBy())) || !validPace(body.demoPaceSeconds())) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        if (!Boolean.TRUE.equals(body.consentGiven())) {
            return error(HttpStatus.BAD_REQUEST, "CONSENT_REQUIRED");
        }
        Map<String, Object> card;
        try {
            card = partners.card(tenant, cardId);
        } catch (PartnerClient.PartnerException failed) {
            return cardRefused(failed);
        }
        CardChangeRequest request = new CardChangeRequest(requestId, tenant, Journey.REPLACE, cardId, body.reason(),
                body.stillHeld() == null ? Boolean.TRUE : body.stillHeld(), body.addressRef(), Boolean.TRUE.equals(body.addressChanged()),
                body.deliveryMethod() == null ? "COURIER" : body.deliveryMethod(),
                body.consentVersion() == null ? "CONSENT_V1" : body.consentVersion(), System.currentTimeMillis(),
                body.raisedBy() == null ? "APP" : "BRANCH", body.raisedBy(), null, null, mode(tenant, body.decisionMode()),
                pace(body.demoPaceSeconds()), properties.policyFor(tenant));
        return started(WorkflowTypes.CARD_REPLACEMENT, WorkflowTypes.cardWorkflowId(tenant, requestId), tenant, requestId,
                Journey.REPLACE, (String) card.get("customerRef"), cardId, request);
    }

    // ---------- recovery cases (C1 to C12) ----------

    /** Reporting is open at all times: the protective block happens at once, inside the case (C1, C4). */
    @PostMapping("/v1/cards/{cardId}/problems")
    ResponseEntity<?> report(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestHeader("Idempotency-Key") String caseId,
            @PathVariable String cardId,
            @RequestBody ProblemBody body) {
        if (!properties.isTenant(tenant)) {
            return error(HttpStatus.BAD_REQUEST, "UNKNOWN_TENANT");
        }
        if (!validKey(caseId) || !isSafeReference(cardId) || body.reason() == null
                || (body.channel() != null && !isSafeReference(body.channel())) || !validPace(body.demoPaceSeconds())) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        Map<String, Object> card;
        try {
            card = partners.card(tenant, cardId);
        } catch (PartnerClient.PartnerException failed) {
            return cardRefused(failed);
        }
        return openCase(tenant, caseId, cardId, (String) card.get("customerRef"), body.reason(),
                body.channel() == null ? "APP" : body.channel(), "CUSTOMER", mode(tenant, body.decisionMode()),
                pace(body.demoPaceSeconds()));
    }

    ResponseEntity<?> openCase(String tenant, String caseId, String cardId, String customerRef, ProblemReason reason, String channel,
            String reportedBy, DecisionMode mode, int pace) {
        RecoveryRequest request = new RecoveryRequest(caseId, tenant, cardId, reason, channel, reportedBy, mode, pace,
                properties.policyFor(tenant));
        return started(WorkflowTypes.CARD_RECOVERY, WorkflowTypes.caseWorkflowId(tenant, caseId), tenant, caseId, Journey.RECOVERY,
                customerRef, cardId, request);
    }

    @GetMapping("/v1/cases/{id}")
    ResponseEntity<?> getCase(@RequestHeader(TENANT_HEADER) String tenant, @PathVariable String id) {
        if (!properties.isTenant(tenant) || !isSafeReference(id)) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        return calls.progress(WorkflowTypes.caseWorkflowId(tenant, id));
    }

    @PostMapping("/v1/cases/{id}/approvals")
    ResponseEntity<?> decideCase(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @PathVariable String id,
            @RequestBody ReviewDecision decision) {
        if (!properties.isTenant(tenant) || !isSafeReference(id)) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        ResponseEntity<?> invalid = CardRequestController.invalidDecision(decision, key);
        if (invalid != null) {
            return invalid;
        }
        return calls.update(WorkflowTypes.caseWorkflowId(tenant, id), WorkflowTypes.REVIEW_UPDATE, ReviewOutcome.class, decision, key);
    }

    @PostMapping("/v1/cases/{id}/otp")
    ResponseEntity<?> caseOtp(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @PathVariable String id,
            @RequestBody CardRequestController.OtpBody body) {
        if (!properties.isTenant(tenant) || !isSafeReference(id)) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        return CardRequestController.checkOtp(calls, partners, tenant, id, WorkflowTypes.caseWorkflowId(tenant, id), body, key);
    }

    // ---------- renewal check (N1) ----------

    /** "Run renewal check": starts a check now. A paused schedule also exists for regular checks. */
    @PostMapping("/v1/renewals/check")
    ResponseEntity<?> renewalCheck(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestHeader("Idempotency-Key") String runId,
            @RequestBody(required = false) RenewalBody body) {
        if (!properties.isTenant(tenant)) {
            return error(HttpStatus.BAD_REQUEST, "UNKNOWN_TENANT");
        }
        RenewalBody options = body == null ? new RenewalBody(null, null) : body;
        if (!validKey(runId) || !validPace(options.demoPaceSeconds())) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        RenewalSweepRequest request = new RenewalSweepRequest(tenant, runId, mode(tenant, options.decisionMode()),
                pace(options.demoPaceSeconds()), properties.policyFor(tenant), null, 0, 0);
        boolean fresh = starter.start(WorkflowTypes.RENEWAL_SWEEP, WorkflowTypes.sweepWorkflowId(tenant, runId), tenant, runId,
                Journey.RENEWAL_SWEEP.name(), null, null, request);
        return ResponseEntity.status(fresh ? HttpStatus.CREATED : HttpStatus.OK)
                .body(Map.of("runId", runId, "status", fresh ? "RUNNING" : "ALREADY_STARTED",
                        "scheduleId", RenewalSchedules.scheduleId(tenant)));
    }

    @GetMapping("/v1/renewals/{runId}")
    ResponseEntity<?> renewalRun(@RequestHeader(TENANT_HEADER) String tenant, @PathVariable String runId) {
        if (!properties.isTenant(tenant) || !isSafeReference(runId)) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        return calls.progress(WorkflowTypes.sweepWorkflowId(tenant, runId));
    }

    /** Runs the paused renewal schedule once, creating it if missing. */
    @PostMapping("/v1/renewals/schedule/trigger")
    ResponseEntity<?> triggerSchedule(@RequestHeader(TENANT_HEADER) String tenant) {
        if (!properties.isTenant(tenant)) {
            return error(HttpStatus.BAD_REQUEST, "UNKNOWN_TENANT");
        }
        try {
            schedules.trigger(tenant);
        } catch (RuntimeException unavailable) {
            return ApiResponses.unavailable("SCHEDULE_UNAVAILABLE");
        }
        return ResponseEntity.accepted().body(Map.of("scheduleId", RenewalSchedules.scheduleId(tenant), "result", "TRIGGERED"));
    }

    // ---------- helpers ----------

    private ResponseEntity<?> started(String type, String workflowId, String tenant, String requestId, Journey journey,
            String customerRef, String cardId, Object input) {
        if (!starter.start(type, workflowId, tenant, requestId, journey.name(), customerRef, cardId, input)) {
            return calls.progress(workflowId);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("requestId", requestId, "journey", journey.name(),
                "oldCardId", cardId, "status", "REQUESTED"));
    }

    static ResponseEntity<?> cardRefused(PartnerClient.PartnerException failed) {
        if (failed.status >= 500) {
            return ApiResponses.unavailable(failed.code);
        }
        if ("NOT_A_PHYSICAL_CARD".equals(failed.code)) {
            return error(HttpStatus.BAD_REQUEST, ErrorTypes.UNSUPPORTED_CARD_TYPE);
        }
        return error(HttpStatus.NOT_FOUND, ErrorTypes.CARD_NOT_FOUND);
    }

    private static ResponseEntity<?> read(java.util.function.Supplier<Object> request) {
        try {
            return ResponseEntity.ok(request.get());
        } catch (PartnerClient.PartnerException failed) {
            return cardRefused(failed);
        }
    }

    private DecisionMode mode(String tenant, DecisionMode requested) {
        return requested == null ? properties.defaultModeFor(tenant) : requested;
    }

    private static int pace(Integer requested) {
        return requested == null ? 0 : requested;
    }

    private static boolean validPace(Integer pace) {
        return pace == null || PACES.contains(pace);
    }

    /** Keys stay short, because derived IDs (a case's reissue, say) add a suffix and must stay within 64. */
    static boolean validKey(String key) {
        return isSafeReference(key) && key.length() <= CardRequestController.MAX_PHYSICAL_KEY_LENGTH;
    }
}
