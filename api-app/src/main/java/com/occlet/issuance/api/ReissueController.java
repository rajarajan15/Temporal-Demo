package com.occlet.issuance.api;

import static com.occlet.issuance.api.ApiResponses.TENANT_HEADER;
import static com.occlet.issuance.api.ApiResponses.error;
import static com.occlet.issuance.api.ApiResponses.isSafeReference;

import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.CardRequest;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.CardType;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.Journey;
import com.occlet.issuance.contracts.ReissueReason;
import com.occlet.issuance.contracts.ReissueRequest;
import com.occlet.issuance.contracts.WorkflowTypes;
import com.occlet.issuance.engine.CardSearchAttributes;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowExecutionAlreadyStarted;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.common.SearchAttributes;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reissues a card. A physical card runs {@code PhysicalReissueWorkflow} (I1 to I15). A virtual card
 * runs the frozen {@code ReissueWorkflow}, only while virtual cards are switched on (conflict K13).
 */
@RestController
class ReissueController {
    private static final int MAX_KEY_LENGTH = 60;
    private static final Set<String> PHYSICAL_REASONS = Set.of("LOST", "STOLEN", "FRAUD", "NOT_RECEIVED", "DETAILS_CHANGED");

    private final WorkflowClient client;
    private final WorkflowCalls calls;
    private final IssuanceProperties properties;
    private final PartnerClient partners;
    private final JourneyStarter starter;

    ReissueController(WorkflowClient client, WorkflowCalls calls, IssuanceProperties properties, PartnerClient partners,
            JourneyStarter starter) {
        this.client = client;
        this.calls = calls;
        this.properties = properties;
        this.partners = partners;
        this.starter = starter;
    }

    /** The virtual fields (product, customer, account, limit) are used only for a virtual card. */
    record ReissueBody(String reason, String productCode, String customerRef, String accountRef, Long spendLimitMinor,
            Boolean consentGiven, String consentVersion, String addressRef, Boolean addressChanged, String raisedBy,
            DecisionMode decisionMode, Integer demoPaceSeconds) {}

    @PostMapping("/v1/cards/{cardId}/reissue")
    ResponseEntity<?> reissue(
            @RequestHeader(TENANT_HEADER) String tenant,
            @RequestHeader("Idempotency-Key") String requestId,
            @PathVariable String cardId,
            @RequestBody ReissueBody body) {
        if (!properties.isTenant(tenant)) {
            return error(HttpStatus.BAD_REQUEST, "UNKNOWN_TENANT");
        }
        if (!isSafeReference(requestId) || requestId.length() > MAX_KEY_LENGTH || !isSafeReference(cardId) || body.reason() == null) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        Map<String, Object> card;
        try {
            card = partners.card(tenant, cardId);
        } catch (PartnerClient.PartnerException failed) {
            // A virtual card, or (as before physical cards) an unknown one the virtual reissue rejects itself.
            if ("NOT_A_PHYSICAL_CARD".equals(failed.code) || (failed.status == 404 && properties.virtualEnabled())) {
                return virtualReissue(tenant, requestId, cardId, body);
            }
            return CardJourneyController.cardRefused(failed);
        }
        return physicalReissue(tenant, requestId, cardId, (String) card.get("customerRef"), body);
    }

    private ResponseEntity<?> physicalReissue(String tenant, String requestId, String cardId, String customerRef, ReissueBody body) {
        if (!CardJourneyController.validKey(requestId) || !PHYSICAL_REASONS.contains(body.reason())
                || (body.addressRef() != null && !isSafeReference(body.addressRef()))
                || (body.raisedBy() != null && !isSafeReference(body.raisedBy()))
                || (body.demoPaceSeconds() != null && !Set.of(0, 1, 3).contains(body.demoPaceSeconds()))) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        // India: explicit consent is needed before a new card is issued.
        if (!Boolean.TRUE.equals(body.consentGiven())) {
            return error(HttpStatus.BAD_REQUEST, "CONSENT_REQUIRED");
        }
        CardChangeRequest request = new CardChangeRequest(requestId, tenant, Journey.REISSUE, cardId, body.reason(), Boolean.TRUE,
                body.addressRef(), Boolean.TRUE.equals(body.addressChanged()), "COURIER",
                body.consentVersion() == null ? "CONSENT_V1" : body.consentVersion(), System.currentTimeMillis(),
                body.raisedBy() == null ? "APP" : "BRANCH", body.raisedBy(), null, null,
                body.decisionMode() == null ? properties.defaultModeFor(tenant) : body.decisionMode(),
                body.demoPaceSeconds() == null ? 0 : body.demoPaceSeconds(), properties.policyFor(tenant));
        String workflowId = WorkflowTypes.cardWorkflowId(tenant, requestId);
        if (!starter.start(WorkflowTypes.PHYSICAL_REISSUE, workflowId, tenant, requestId, Journey.REISSUE.name(), customerRef,
                cardId, request)) {
            return calls.progress(workflowId);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("requestId", requestId, "journey", Journey.REISSUE.name(),
                "oldCardId", cardId, "status", "REQUESTED"));
    }

    private ResponseEntity<?> virtualReissue(String tenant, String requestId, String cardId, ReissueBody body) {
        if (!properties.virtualEnabled()) {
            return error(HttpStatus.BAD_REQUEST, ErrorTypes.UNSUPPORTED_CARD_TYPE);
        }
        ReissueReason reason;
        try {
            reason = ReissueReason.valueOf(body.reason());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        if (!isSafeReference(body.productCode()) || !isSafeReference(body.customerRef())
                || !isSafeReference(body.accountRef()) || body.spendLimitMinor() == null) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        CardRequest newCard = new CardRequest(requestId + "-new", tenant, CardType.VIRTUAL, body.productCode(),
                body.customerRef(), body.accountRef(), body.spendLimitMinor(), properties.settingsFor(tenant));
        ReissueRequest request = new ReissueRequest(requestId, tenant, cardId, reason, newCard);
        WorkflowStub stub = client.newUntypedWorkflowStub(
                WorkflowTypes.REISSUE,
                WorkflowOptions.newBuilder()
                        .setWorkflowId(reissueWorkflowId(tenant, requestId))
                        .setTaskQueue(properties.taskQueue())
                        .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                        .setTypedSearchAttributes(SearchAttributes.newBuilder()
                                .set(CardSearchAttributes.TENANT_ID, tenant)
                                .set(CardSearchAttributes.REQUEST_ID, requestId)
                                .set(CardSearchAttributes.CARD_TYPE, CardType.VIRTUAL.name())
                                .set(CardSearchAttributes.CARD_ID, cardId)
                                .set(CardSearchAttributes.CARD_STATUS, CardStatus.REQUESTED.name())
                                .build())
                        .build());
        try {
            stub.start(request);
        } catch (WorkflowExecutionAlreadyStarted duplicate) {
            return calls.progress(reissueWorkflowId(tenant, requestId));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "requestId", requestId, "oldCardId", cardId, "newCardRequestId", newCard.requestId(), "status", "REQUESTED"));
    }

    /** The virtual reissue path. A physical reissue is read through /v1/card-requests/{id}. */
    @GetMapping("/v1/reissues/{id}")
    ResponseEntity<?> get(@RequestHeader(TENANT_HEADER) String tenant, @PathVariable String id) {
        if (!properties.isTenant(tenant) || !isSafeReference(id)) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND");
        }
        return calls.progress(reissueWorkflowId(tenant, id));
    }

    private static String reissueWorkflowId(String tenant, String requestId) {
        return "reissue-" + tenant + "-" + requestId;
    }
}
