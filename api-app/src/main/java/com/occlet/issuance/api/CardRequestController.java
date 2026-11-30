package com.occlet.issuance.api;

import static com.occlet.issuance.api.ApiResponses.TENANT_HEADER;
import static com.occlet.issuance.api.ApiResponses.error;
import static com.occlet.issuance.api.ApiResponses.isSafeFreeText;
import static com.occlet.issuance.api.ApiResponses.isSafeReference;

import com.occlet.issuance.contracts.Actor;
import com.occlet.issuance.contracts.CancelOutcome;
import com.occlet.issuance.contracts.CancelRequest;
import com.occlet.issuance.contracts.CardRequest;
import com.occlet.issuance.contracts.CardType;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.FundingType;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.PhysicalCardRequest;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import com.occlet.issuance.engine.CardSearchAttributes;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowExecutionAlreadyStarted;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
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
 * Card request endpoints. Physical debit and credit cards run the physical journeys. Virtual cards are
 * refused with UNSUPPORTED_CARD_TYPE unless {@code issuance.card-types.virtual-enabled} is set (K12).
 */
@RestController
class CardRequestController {
    static final int MAX_PHYSICAL_KEY_LENGTH = 48;
    private static final Set<String> CHANNELS = Set.of("APP", "NET_BANKING", "BRANCH", "PHONE", "STAFF");
    private static final Set<String> STAFF_CHANNELS = Set.of("BRANCH", "PHONE", "STAFF");
    private static final Set<String> DELIVERY = Set.of("COURIER", "POST", "BRANCH");
    private static final Set<String> INCOME = Set.of("HIGH", "MEDIUM", "LOW", "NONE");
    private static final Set<Integer> PACES = Set.of(0, 1, 3);
    private static final Pattern CONTROLS = Pattern.compile("[A-Z_]{2,20}(,[A-Z_]{2,20}){0,6}");

    private final WorkflowClient client;
    private final WorkflowCalls calls;
    private final IssuanceProperties properties;
    private final JourneyStarter starter;
    private final PartnerClient partners;

    CardRequestController(WorkflowClient client, WorkflowCalls calls, IssuanceProperties properties, JourneyStarter starter,
            PartnerClient partners) {
        this.client = client;
        this.calls = calls;
        this.properties = properties;
        this.starter = starter;
        this.partners = partners;
    }

    /**
     * Physical fields are ignored for a virtual card. References only: the name on the card and the
     * delivery address are references, never the values themselves.
     */
    record CreateCardBody(CardType cardType, String productCode, String customerRef, String accountRef, Long spendLimitMinor,
            FundingType fundingType, String channel, String raisedBy, String nameRef, String addressRef, String deliveryMethod,
            String incomeBand, Long requestedLimitMinor, String disclosureVersion, Boolean consentGiven, String consentVersion,
            List<String> documentRefs, DecisionMode decisionMode, Integer demoPaceSeconds) {}

    record OtpBody(String code) {}

    @PostMapping("/v1/card-requests")
    ResponseEntity<?> create(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestHeader("Idempotency-Key") String requestId,
            @RequestBody CreateCardBody body) {
        if (!properties.isTenant(tenant)) {
            return error(HttpStatus.BAD_REQUEST, "UNKNOWN_TENANT");
        }
        if (!isSafeReference(requestId) || !isSafeReference(body.productCode())
                || !isSafeReference(body.customerRef()) || !isSafeReference(body.accountRef())) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        if (body.cardType() == CardType.PHYSICAL) {
            return createPhysical(tenant, requestId, body);
        }
        if (body.cardType() != CardType.VIRTUAL || !properties.virtualEnabled()) {
            return error(HttpStatus.BAD_REQUEST, ErrorTypes.UNSUPPORTED_CARD_TYPE);
        }
        if (body.spendLimitMinor() == null) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        CardRequest request = new CardRequest(requestId, tenant, body.cardType(), body.productCode(),
                body.customerRef(), body.accountRef(), body.spendLimitMinor(), properties.settingsFor(tenant));
        WorkflowStub stub = client.newUntypedWorkflowStub(
                WorkflowTypes.VIRTUAL_CARD,
                WorkflowOptions.newBuilder()
                        .setWorkflowId(cardWorkflowId(tenant, requestId))
                        .setTaskQueue(properties.taskQueue())
                        .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                        .setTypedSearchAttributes(CardSearchAttributes.initial(request))
                        .build());
        try {
            stub.start(request);
        } catch (WorkflowExecutionAlreadyStarted duplicate) {
            return calls.progress(cardWorkflowId(tenant, requestId));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("requestId", requestId, "status", "REQUESTED"));
    }

    private ResponseEntity<?> createPhysical(String tenant, String requestId, CreateCardBody body) {
        String channel = body.channel() == null ? "APP" : body.channel();
        boolean staff = STAFF_CHANNELS.contains(channel);
        boolean credit = body.fundingType() == FundingType.CREDIT;
        if (requestId.length() > MAX_PHYSICAL_KEY_LENGTH || body.fundingType() == null || !CHANNELS.contains(channel)
                || !isSafeReference(body.nameRef()) || !isSafeReference(body.addressRef())
                || (body.deliveryMethod() != null && !DELIVERY.contains(body.deliveryMethod()))
                || (staff != (body.raisedBy() != null)) || (body.raisedBy() != null && !isSafeReference(body.raisedBy()))
                || !isSafeReference(body.disclosureVersion()) || !isSafeReference(body.consentVersion())
                || (credit && (body.incomeBand() == null || !INCOME.contains(body.incomeBand()) || body.requestedLimitMinor() == null))
                || (body.documentRefs() != null && (body.documentRefs().size() > 5
                        || !body.documentRefs().stream().allMatch(ApiResponses::isSafeReference)))
                || (body.demoPaceSeconds() != null && !PACES.contains(body.demoPaceSeconds()))) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        // Spec step 6: consent is explicit and never assumed.
        if (!Boolean.TRUE.equals(body.consentGiven())) {
            return error(HttpStatus.BAD_REQUEST, "CONSENT_REQUIRED");
        }
        PhysicalCardRequest request = new PhysicalCardRequest(requestId, tenant, CardType.PHYSICAL, body.fundingType(),
                body.productCode(), body.customerRef(), body.accountRef(), channel, body.raisedBy(), body.nameRef(),
                body.addressRef(), body.deliveryMethod() == null ? "COURIER" : body.deliveryMethod(),
                credit ? body.incomeBand() : null, credit ? body.requestedLimitMinor() : null, body.disclosureVersion(),
                body.consentVersion(), System.currentTimeMillis(), body.documentRefs() == null ? List.of() : body.documentRefs(),
                body.decisionMode() == null ? properties.defaultModeFor(tenant) : body.decisionMode(),
                body.demoPaceSeconds() == null ? 0 : body.demoPaceSeconds(), properties.policyFor(tenant));
        String workflowId = cardWorkflowId(tenant, requestId);
        if (!starter.start(WorkflowTypes.PHYSICAL_CARD, workflowId, tenant, requestId, Journey.ISSUE.name(), body.customerRef(),
                null, request)) {
            return calls.progress(workflowId);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("requestId", requestId, "status", "REQUESTED",
                "journey", Journey.ISSUE.name()));
    }

    @GetMapping("/v1/card-requests/{id}")
    ResponseEntity<?> get(@RequestHeader(TENANT_HEADER) String tenant, @PathVariable String id) {
        if (!properties.isTenant(tenant) || !isSafeReference(id)) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        return calls.progress(cardWorkflowId(tenant, id));
    }

    /**
     * Requests and cases for a tenant, from Temporal visibility (pulled forward from M7, conflict K11).
     * Visibility is eventually consistent, so a request just started can take a moment to appear.
     */
    @GetMapping("/v1/card-requests")
    ResponseEntity<?> list(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestParam(required = false) String journey,
            @RequestParam(required = false) String pendingActor,
            @RequestParam(required = false) String customerRef,
            @RequestParam(required = false) Boolean open) {
        if (!properties.isTenant(tenant) || (journey != null && !isEnum(Journey.class, journey))
                || (pendingActor != null && !Set.of("OPERATOR", "CUSTOMER").contains(pendingActor))
                || (customerRef != null && !isSafeReference(customerRef))) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        return calls.list(tenant, journey, pendingActor, customerRef, Boolean.TRUE.equals(open));
    }

    /** A decision on a parked request, from an operator or the customer. OTP results come only from the OTP endpoint. */
    @PostMapping("/v1/card-requests/{id}/approvals")
    ResponseEntity<?> review(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @PathVariable String id,
            @RequestBody ReviewDecision decision) {
        if (!properties.isTenant(tenant) || !isSafeReference(id)) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        ResponseEntity<?> invalid = invalidDecision(decision, key);
        if (invalid != null) {
            return invalid;
        }
        return calls.update(cardWorkflowId(tenant, id), WorkflowTypes.REVIEW_UPDATE, ReviewOutcome.class, decision, key);
    }

    /** Checks an OTP with the OTP service, then sends the workflow only the result (amendment A18). */
    @PostMapping("/v1/card-requests/{id}/otp")
    ResponseEntity<?> otp(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @PathVariable String id,
            @RequestBody OtpBody body) {
        if (!properties.isTenant(tenant) || !isSafeReference(id)) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        return checkOtp(calls, partners, tenant, id, cardWorkflowId(tenant, id), body, key);
    }

    /** Refused with 409 CANNOT_CANCEL from the point of no return. Offer "Close this card" instead (K7). */
    @PostMapping("/v1/card-requests/{id}/cancel")
    ResponseEntity<?> cancel(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @PathVariable String id,
            @RequestBody(required = false) CancelRequest request) {
        if (!properties.isTenant(tenant) || !isSafeReference(id)) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        CancelRequest cancel = request == null ? new CancelRequest(null) : request;
        // The reason is free text that enters workflow history, so it must not be able to carry a card number.
        if ((key != null && !isSafeReference(key)) || !isSafeFreeText(cancel.reason())) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        return calls.update(cardWorkflowId(tenant, id), WorkflowTypes.CANCEL_UPDATE, CancelOutcome.class, cancel, key);
    }

    static String cardWorkflowId(String tenant, String requestId) {
        return WorkflowTypes.cardWorkflowId(tenant, requestId);
    }

    /** Shared by card requests and cases. Null when the decision may be sent. */
    static ResponseEntity<?> invalidDecision(ReviewDecision decision, String key) {
        if (decision == null || decision.action() == null || !isSafeReference(decision.reviewer())
                || (key != null && !isSafeReference(key))
                || (decision.reasonCode() != null && !isSafeReference(decision.reasonCode()))
                || (decision.controls() != null && !CONTROLS.matcher(decision.controls()).matches())
                || (decision.limitMinor() != null && (decision.limitMinor() <= 0 || decision.limitMinor() > 100_000_000L))
                || decision.note() != null) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        // Only the API itself speaks as SYSTEM, after checking an OTP.
        if (decision.role() == Actor.SYSTEM || decision.action() == ReviewAction.OTP_VERIFIED
                || decision.action() == ReviewAction.OTP_WRONG) {
            return error(HttpStatus.FORBIDDEN, ErrorTypes.ROLE_NOT_ALLOWED);
        }
        return null;
    }

    static ResponseEntity<?> checkOtp(WorkflowCalls calls, PartnerClient partners, String tenant, String requestId,
            String workflowId, OtpBody body, String key) {
        if (body == null || body.code() == null || !body.code().matches("\\d{4,8}") || (key != null && !isSafeReference(key))) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        if (!calls.pendingKindIs(workflowId, "OTP_ENTRY")) {
            return error(HttpStatus.CONFLICT, "NO_OTP_PENDING");
        }
        PartnerClient.OtpResult result;
        try {
            result = partners.verifyOtp(tenant, requestId, body.code());
        } catch (PartnerClient.PartnerException failed) {
            return failed.status >= 500 ? ApiResponses.unavailable(failed.code) : error(HttpStatus.CONFLICT, failed.code);
        }
        ReviewDecision decision = new ReviewDecision(result.verified() ? ReviewAction.OTP_VERIFIED : ReviewAction.OTP_WRONG,
                "otp-service", Actor.SYSTEM, null, null, null, String.valueOf(result.attemptsLeft()));
        ResponseEntity<?> sent = calls.update(workflowId, WorkflowTypes.REVIEW_UPDATE, ReviewOutcome.class, decision, key);
        if (!sent.getStatusCode().is2xxSuccessful()) {
            return sent;
        }
        return ResponseEntity.ok(Map.of("verified", result.verified(), "attemptsLeft", result.attemptsLeft(),
                "locked", result.locked()));
    }

    private static <E extends Enum<E>> boolean isEnum(Class<E> type, String value) {
        try {
            Enum.valueOf(type, value);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
