package com.occlet.issuance.api;

import static com.occlet.issuance.api.ApiResponses.error;
import static com.occlet.issuance.api.ApiResponses.isSafeReference;

import com.occlet.issuance.contracts.PartnerEvent;
import com.occlet.issuance.contracts.ProblemReason;
import com.occlet.issuance.contracts.ProcessorEvent;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowNotFoundException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Webhooks are untrusted input. The handler checks the shared secret and the tenant, routes by
 * request ID (amendment A5), signals the workflow and answers at once. It never waits for the
 * workflow. Duplicates are ignored inside the workflow by event ID.
 */
@RestController
class WebhookController {
    private static final Logger LOG = LoggerFactory.getLogger(WebhookController.class);

    static final String ATM_CAPTURED = "ATM_CAPTURED";

    private final WorkflowClient client;
    private final IssuanceProperties properties;
    private final CardJourneyController journeys;
    private final PartnerClient partners;

    WebhookController(WorkflowClient client, IssuanceProperties properties, CardJourneyController journeys,
            PartnerClient partners) {
        this.client = client;
        this.properties = properties;
        this.journeys = journeys;
        this.partners = partners;
    }

    record ProcessorWebhook(String eventId, String tenantId, String requestId, String cardId, String type) {}

    /** Bureau, courier and processor events for a physical journey. */
    record PartnerWebhook(String eventId, String tenantId, String requestId, String cardId, String source, String type,
            String ref, String detail) {}

    /**
     * Routes by the business request ID the partner carries (A5): every physical journey runs under
     * card-{tenant}-{requestId}, so no visibility lookup is needed. Early events are kept by the workflow.
     */
    @PostMapping("/v1/webhooks/partner")
    ResponseEntity<?> partner(
            @RequestHeader(value = "X-Webhook-Secret", required = false) String secret,
            @RequestBody PartnerWebhook event) {
        if (!secretMatches(secret)) {
            return error(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE");
        }
        if (!properties.isTenant(event.tenantId()) || !isSafeReference(event.requestId()) || !isSafeReference(event.eventId())
                || !isSafeReference(event.type()) || !isSafeReference(event.source())
                || (event.cardId() != null && !isSafeReference(event.cardId()))
                || (event.ref() != null && !isSafeReference(event.ref()))
                || (event.detail() != null && !isSafeReference(event.detail()))) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_EVENT");
        }
        String workflowId = WorkflowTypes.cardWorkflowId(event.tenantId(), event.requestId());
        try {
            client.newUntypedWorkflowStub(workflowId).signal(WorkflowTypes.PARTNER_EVENT_SIGNAL, new PartnerEvent(
                    event.eventId(), event.source(), event.type(), event.cardId(), event.ref(), event.detail()));
        } catch (WorkflowNotFoundException unknownOrFinished) {
            LOG.info("Ignored partner event {} for {}: no running workflow", event.eventId(), workflowId);
            return ResponseEntity.accepted().body(Map.of("result", "IGNORED"));
        }
        return ResponseEntity.accepted().body(Map.of("result", "ACCEPTED"));
    }

    @PostMapping("/v1/webhooks/processor")
    ResponseEntity<?> processor(
            @RequestHeader(value = "X-Webhook-Secret", required = false) String secret,
            @RequestBody ProcessorWebhook event) {
        if (!secretMatches(secret)) {
            return error(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE");
        }
        if (!properties.isTenant(event.tenantId()) || !isSafeReference(event.requestId())
                || !isSafeReference(event.eventId()) || !isSafeReference(event.cardId())) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_EVENT");
        }
        if (ATM_CAPTURED.equals(event.type())) {
            return atmCaptured(event);
        }
        String workflowId = CardRequestController.cardWorkflowId(event.tenantId(), event.requestId());
        try {
            client.newUntypedWorkflowStub(workflowId).signal(
                    WorkflowTypes.PROCESSOR_EVENT_SIGNAL, new ProcessorEvent(event.eventId(), event.cardId(), event.type()));
        } catch (WorkflowNotFoundException unknownOrFinished) {
            LOG.info("Ignored processor event {} for {}: no running workflow", event.eventId(), workflowId);
            return ResponseEntity.accepted().body(Map.of("result", "IGNORED"));
        }
        return ResponseEntity.accepted().body(Map.of("result", "ACCEPTED"));
    }

    /**
     * The bank detects a problem (C1): an ATM kept the card. A recovery case is opened, its ID taken from
     * the event ID, so a repeated webhook finds the case already open instead of opening a second one.
     */
    private ResponseEntity<?> atmCaptured(ProcessorWebhook event) {
        String customerRef;
        try {
            customerRef = (String) partners.card(event.tenantId(), event.cardId()).get("customerRef");
        } catch (PartnerClient.PartnerException failed) {
            return failed.status >= 500 ? ApiResponses.unavailable(failed.code) : error(HttpStatus.BAD_REQUEST, "INVALID_EVENT");
        }
        String caseId = caseIdFor(event.eventId());
        ResponseEntity<?> opened = journeys.openCase(event.tenantId(), caseId, event.cardId(), customerRef,
                ProblemReason.CAPTURED_BY_ATM, "ATM", "BANK", properties.defaultModeFor(event.tenantId()), 0);
        return ResponseEntity.accepted().body(Map.of("result", opened.getStatusCode().value() == 201 ? "CASE_OPENED" : "DUPLICATE",
                "caseId", caseId));
    }

    /** "atm-" and the event's UUID with digits turned into letters: short, stable, and never a digit run. */
    static String caseIdFor(String eventId) {
        String letters = "ghijklmnop";
        StringBuilder id = new StringBuilder("atm-");
        for (char c : eventId.replace("evt_", "").replace("-", "").toCharArray()) {
            id.append(Character.isDigit(c) ? letters.charAt(c - 48) : c);
            if (id.length() >= 28) {
                break;
            }
        }
        return id.toString();
    }

    /** Constant-time comparison, so response timing reveals nothing about the secret. */
    private boolean secretMatches(String provided) {
        String expected = properties.webhooks().secret();
        if (provided == null || expected == null || expected.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(provided.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
    }
}
