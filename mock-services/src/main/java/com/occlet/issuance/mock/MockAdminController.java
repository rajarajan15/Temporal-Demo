package com.occlet.issuance.mock;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Controls the mocks during a demo. */
@RestController
@RequestMapping("/mock-admin")
class MockAdminController {
    private final MockGate gate;
    private final ProcessorStore store;
    private final CallbackSender callbacks;
    private final PartnerStore partners;
    private final PartnerEvents events;

    MockAdminController(MockGate gate, ProcessorStore store, CallbackSender callbacks, PartnerStore partners, PartnerEvents events) {
        this.gate = gate;
        this.store = store;
        this.callbacks = callbacks;
        this.partners = partners;
        this.events = events;
    }

    record EventBody(String type, String detail) {}

    record ExpiryBody(Long inSeconds) {}

    // ---------- physical card demo controls ----------

    /** Automatic partner events for a tenant: a clean bureau order and delivery run without buttons. */
    @PutMapping("/partners/{tenant}")
    ResponseEntity<Void> setPartners(@PathVariable String tenant, @RequestBody PartnerEvents.AutoRule rule) {
        events.setAuto(tenant, rule);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/partners/{tenant}")
    PartnerEvents.AutoRule partners(@PathVariable String tenant) {
        return events.auto(tenant);
    }

    /** The bureau and courier events possible now for a request, for the demo panel. */
    @GetMapping("/events/{tenant}/{requestId}/next")
    Map<String, Object> nextEvents(@PathVariable String tenant, @PathVariable String requestId) {
        return Map.of("events", partners.next(tenant, requestId));
    }

    /** UI -> mock admin -> mock sends a webhook -> API signals the workflow. */
    @PostMapping("/events/{tenant}/{requestId}")
    ResponseEntity<Map<String, String>> sendEvent(@PathVariable String tenant, @PathVariable String requestId,
            @RequestBody EventBody body) {
        String eventId = events.trigger(tenant, requestId, body.type(), body.detail());
        return ResponseEntity.accepted().body(Map.of("eventId", eventId, "type", body.type()));
    }

    /** Bureau orders and courier shipments, for the production and delivery board. */
    @GetMapping("/production/{tenant}")
    Map<String, Object> production(@PathVariable String tenant) {
        return Map.of("orders", partners.tracks(tenant), "totals", partners.production(tenant));
    }

    /** The bank detects a problem: an ATM kept the card. Opens a recovery case through the processor webhook. */
    @PostMapping("/cards/{tenant}/{cardId}/atm-capture")
    ResponseEntity<Map<String, String>> atmCapture(@PathVariable String tenant, @PathVariable String cardId) {
        ProcessorStore.PhysicalView card = store.view(tenant, cardId);
        String eventId = callbacks.atmCaptured(tenant, card.originRequestId(), cardId);
        return ResponseEntity.accepted().body(Map.of("eventId", eventId));
    }

    /** Spec step 46: a first purchase. The processor approves or declines, then tells the journey. */
    @PostMapping("/cards/{tenant}/{cardId}/first-use")
    ResponseEntity<ProcessorStore.Authorisation> firstUse(@PathVariable String tenant, @PathVariable String cardId) {
        ProcessorStore.Authorisation result = store.firstUse(tenant, cardId);
        if (result.originRequestId() != null) {
            callbacks.partnerEvent(tenant, result.originRequestId(), cardId, "PROCESSOR",
                    result.approved() ? "FIRST_USE_APPROVED" : "FIRST_USE_DECLINED", cardId, result.reason(), 50);
        }
        return ResponseEntity.ok(result);
    }

    /** Brings a card's expiry close, so "Run renewal check" finds it. */
    @PostMapping("/cards/{tenant}/{cardId}/expire-soon")
    ProcessorStore.PhysicalView expireSoon(@PathVariable String tenant, @PathVariable String cardId,
            @RequestBody(required = false) ExpiryBody body) {
        return store.expireSoon(tenant, cardId, body == null || body.inSeconds() == null ? 240 : body.inSeconds());
    }

    /** The fixed demo OTP, shown on screen. */
    @GetMapping("/otp")
    Map<String, String> otp() {
        return Map.of("code", partners.demoOtpCode());
    }

    @PutMapping("/failures/{tenant}/{mock}/{operation}")
    ResponseEntity<Void> setFailure(@PathVariable String tenant, @PathVariable String mock,
            @PathVariable String operation, @RequestBody FailureRule rule) {
        gate.setRule(tenant, mock, operation, rule);
        return ResponseEntity.noContent().build();
    }

    /** How the processor delivers confirmation callbacks for a tenant: NORMAL, DELAY, DUPLICATE or NEVER. */
    @PutMapping("/callbacks/{tenant}")
    ResponseEntity<Void> setCallbacks(@PathVariable String tenant, @RequestBody CallbackSender.CallbackRule rule) {
        callbacks.setRule(tenant, rule);
        return ResponseEntity.noContent().build();
    }

    /** Creates an active card at the processor that the platform never issued. */
    @PostMapping("/cards/{tenant}/orphan")
    ResponseEntity<ProcessorStore.Created> orphan(@PathVariable String tenant) {
        return ResponseEntity.status(HttpStatus.CREATED).body(store.createOrphan(tenant));
    }

    @PostMapping("/reset")
    ResponseEntity<Void> reset() {
        gate.reset();
        store.reset();
        callbacks.reset();
        partners.reset();
        events.reset();
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/cards/{tenant}")
    List<ProcessorStore.CardView> cards(@PathVariable String tenant) {
        return store.list(tenant);
    }

    @GetMapping("/counters/{tenant}")
    Map<String, Object> counters(@PathVariable String tenant) {
        return gate.counters(tenant);
    }
}
