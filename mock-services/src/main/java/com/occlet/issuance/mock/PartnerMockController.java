package com.occlet.issuance.mock;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Mock partners for physical cards: core banking, screening, credit, card bureau, courier, OTP, and the
 * processor's physical card lifecycle. Every write goes through {@link MockGate}, so failure injection
 * and idempotency work as for the virtual mocks. Words in references steer outcomes, as KYC does.
 */
@RestController
class PartnerMockController {
    private static final String KEY = "Idempotency-Key";
    private static final Map<String, String> OK = Map.of("result", "OK");

    private final MockGate gate;
    private final PartnerStore partners;
    private final ProcessorStore processor;
    private final PartnerEvents events;

    PartnerMockController(MockGate gate, PartnerStore partners, ProcessorStore processor, PartnerEvents events) {
        this.gate = gate;
        this.partners = partners;
        this.processor = processor;
        this.events = events;
    }

    record ApplicationBody(String customerRef, String accountRef, String productCode) {}
    record ReleaseBody(String registrationKey) {}
    record AccountBody(String accountRef, String fundingType) {}
    record CustomerBody(String customerRef, String accountRef) {}
    record AddressBody(String addressRef) {}
    record CardAccountBody(String customerRef, String accountRef, String fundingType, Long limitMinor) {}
    record CloseAccountBody(String setupKey) {}
    record FeeBody(String accountRef, Long amountMinor) {}
    record ChargeBody(String chargeKey) {}
    record CreditBody(String customerRef, String incomeBand, Long requestedLimitMinor) {}
    record CourierBody(String op, String cardId, String deliveryMethod, String addressRef) {}
    record PrintBody(String cardId, Integer chunk) {}
    record CreationBody(String creationKey) {}
    record VerifyBody(String tenantId, String requestId, String code) {}

    // ---------- core banking ----------

    @PostMapping("/core-banking/applications")
    Map<String, String> register(@RequestHeader(KEY) String key, @RequestBody ApplicationBody body) {
        return gate.execute("core-banking", "registerApplication", key, () -> {
            partners.registerApplication(key, body.customerRef(), body.accountRef(), body.productCode());
            return OK;
        });
    }

    @PostMapping("/core-banking/applications/release")
    Map<String, String> release(@RequestHeader(KEY) String key, @RequestBody ReleaseBody body) {
        return gate.execute("core-banking", "releaseApplication", key, () -> {
            partners.releaseApplication(body.registrationKey());
            return OK;
        });
    }

    @PostMapping("/core-banking/accounts/check")
    Map<String, String> account(@RequestHeader(KEY) String key, @RequestBody AccountBody body) {
        return gate.execute("core-banking", "checkAccount", key, () -> {
            partners.checkAccount(body.accountRef(), body.fundingType());
            return OK;
        });
    }

    /** "ineligible" in the customer or account reference fails the check. */
    @PostMapping("/core-banking/eligibility")
    Map<String, Object> eligibility(@RequestHeader(KEY) String key, @RequestBody CustomerBody body) {
        return gate.execute("core-banking", "eligibility", key, () -> outcome(
                has(body.customerRef(), "ineligible") || has(body.accountRef(), "ineligible") ? "NOT_ELIGIBLE" : "ELIGIBLE", null));
    }

    /** "unverified" in the address reference fails verification. */
    @PostMapping("/core-banking/addresses/verify")
    Map<String, Object> address(@RequestHeader(KEY) String key, @RequestBody AddressBody body) {
        return gate.execute("core-banking", "verifyAddress", key, () ->
                outcome(has(body.addressRef(), "unverified") ? "UNVERIFIED" : "VERIFIED", null));
    }

    @PostMapping("/core-banking/card-accounts")
    Map<String, String> cardAccount(@RequestHeader(KEY) String key, @RequestBody CardAccountBody body) {
        return gate.execute("core-banking", "setUpCardAccount", key, () ->
                Map.of("accountId", partners.setUpCardAccount(key, body.fundingType())));
    }

    @PostMapping("/core-banking/card-accounts/close")
    Map<String, String> closeCardAccount(@RequestHeader(KEY) String key, @RequestBody CloseAccountBody body) {
        return gate.execute("core-banking", "closeCardAccount", key, () -> {
            partners.closeCardAccount(body.setupKey());
            return OK;
        });
    }

    @PostMapping("/core-banking/fees")
    Map<String, Long> fee(@RequestHeader(KEY) String key, @RequestBody FeeBody body) {
        return gate.execute("core-banking", "chargeFee", key, () ->
                Map.of("chargedMinor", partners.chargeFee(key, body.amountMinor() == null ? 0 : body.amountMinor())));
    }

    @PostMapping("/core-banking/fees/reverse")
    Map<String, String> reverseFee(@RequestHeader(KEY) String key, @RequestBody ChargeBody body) {
        return gate.execute("core-banking", "reverseFee", key, () -> {
            partners.reverseFee(body.chargeKey());
            return OK;
        });
    }

    @PostMapping("/core-banking/fees/settle")
    Map<String, String> settleFee(@RequestHeader(KEY) String key, @RequestBody ChargeBody body) {
        return gate.execute("core-banking", "settleFee", key, () -> OK);
    }

    // ---------- screening and credit ----------

    /** "match" in the customer reference is a possible sanctions match. */
    @PostMapping("/screening/sanctions")
    Map<String, Object> sanctions(@RequestHeader(KEY) String key, @RequestBody CustomerBody body) {
        return gate.execute("screening", "sanctions", key, () ->
                outcome(has(body.customerRef(), "match") ? "POSSIBLE_MATCH" : "CLEAR", null));
    }

    /** "recentchange" or "fraud" in a reference is a fraud signal. */
    @PostMapping("/screening/fraud")
    Map<String, Object> fraud(@RequestHeader(KEY) String key, @RequestBody CustomerBody body) {
        return gate.execute("screening", "fraud", key, () -> outcome(
                has(body.customerRef(), "recentchange") || has(body.customerRef(), "fraud") || has(body.accountRef(), "fraud")
                        ? "ELEVATED" : "LOW", null));
    }

    /** HIGH and MEDIUM approve (MEDIUM up to 2,000.00), LOW offers half, NONE declines. */
    @PostMapping("/credit/assessments")
    Map<String, Object> credit(@RequestHeader(KEY) String key, @RequestBody CreditBody body) {
        return gate.execute("credit", "assess", key, () -> {
            long requested = body.requestedLimitMinor() == null ? 0 : body.requestedLimitMinor();
            return switch (body.incomeBand() == null ? "NONE" : body.incomeBand()) {
                case "HIGH" -> outcome("APPROVE", requested);
                case "MEDIUM" -> requested <= 200_000 ? outcome("APPROVE", requested) : outcome("LOWER", 200_000L);
                case "LOW" -> outcome("LOWER", Math.max(10_000, requested / 2));
                default -> outcome("DECLINE", 0L);
            };
        });
    }

    // ---------- bureau and courier ----------

    @PostMapping("/bureau/orders")
    Map<String, String> bureau(@RequestHeader(KEY) String key, @RequestBody Map<String, String> body) {
        String op = body.get("op");
        Map<String, String> result = gate.execute("bureau", op == null ? "unknown" : op.toLowerCase(Locale.ROOT), key, () ->
                Map.of("result", partners.bureau(key, op, body.get("cardId"), body)));
        if ("SUBMIT".equals(op)) {
            events.afterSubmit(MockGate.tenantOf(key), key.split(":", 3)[1]);
        }
        return result;
    }

    @PostMapping("/bureau/print-data")
    Map<String, String> printData(@RequestHeader(KEY) String key, @RequestBody PrintBody body) {
        return gate.execute("bureau", "printData", key, () -> OK);
    }

    @PostMapping("/courier/shipments")
    Map<String, String> courier(@RequestHeader(KEY) String key, @RequestBody CourierBody body) {
        Map<String, String> result = gate.execute("courier", body.op() == null ? "unknown" : body.op().toLowerCase(Locale.ROOT),
                key, () -> Map.of("trackingRef", partners.courier(key, body.op(), body.cardId())));
        if ("DISPATCH".equals(body.op()) || "REDISPATCH".equals(body.op())) {
            events.afterDispatch(MockGate.tenantOf(key), key.split(":", 3)[1]);
        }
        return result;
    }

    // ---------- OTP ----------

    @PostMapping("/otp/send")
    Map<String, String> sendOtp(@RequestHeader(KEY) String key) {
        return gate.execute("otp", "send", key, () -> {
            partners.sendOtp(key);
            return OK;
        });
    }

    @PostMapping("/otp/reset")
    Map<String, String> resetOtp(@RequestHeader(KEY) String key) {
        return gate.execute("otp", "reset", key, () -> {
            partners.resetOtp(key);
            return OK;
        });
    }

    /** Called by the API only. Never cached: every attempt counts. */
    @PostMapping("/otp/verify")
    PartnerStore.OtpResult verifyOtp(@RequestBody VerifyBody body) {
        if (body.tenantId() == null || body.requestId() == null) {
            throw new MockException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        return gate.read("otp", "verify", body.tenantId(), () -> partners.verifyOtp(body.tenantId(), body.requestId(), body.code()));
    }

    // ---------- processor: physical cards ----------

    @PostMapping("/processor/physical-cards")
    ProcessorStore.Created createPhysical(@RequestHeader(KEY) String key, @RequestBody Map<String, String> attributes) {
        return gate.execute("processor", "createPhysicalCard", key, () -> processor.createPhysical(key, attributes));
    }

    @PostMapping("/processor/physical-cards/release")
    Map<String, String> releasePhysical(@RequestHeader(KEY) String key, @RequestBody CreationBody body) {
        return gate.execute("processor", "releaseCard", key, () -> {
            processor.releasePhysical(MockGate.tenantOf(key), body.creationKey());
            return OK;
        });
    }

    @PostMapping("/processor/cards/{cardId}/ops/{op}")
    Map<String, String> operate(@RequestHeader(KEY) String key, @PathVariable String cardId, @PathVariable String op,
            @RequestBody(required = false) Map<String, String> params) {
        return gate.execute("processor", op.toLowerCase(Locale.ROOT), key, () ->
                Map.of("status", processor.operate(MockGate.tenantOf(key), cardId, op, params == null ? Map.of() : params)));
    }

    @GetMapping("/processor/cards/{cardId}")
    ProcessorStore.PhysicalView card(@RequestHeader("X-Tenant-Id") String tenant, @PathVariable String cardId) {
        return gate.read("processor", "getCard", tenant, () -> processor.view(tenant, cardId));
    }

    @GetMapping("/processor/customer-cards")
    List<ProcessorStore.PhysicalView> customerCards(@RequestHeader("X-Tenant-Id") String tenant, @RequestParam String customerRef) {
        return gate.read("processor", "customerCards", tenant, () -> processor.byCustomer(tenant, customerRef));
    }

    @GetMapping("/processor/expiring")
    ProcessorStore.ExpiringPage expiring(@RequestHeader("X-Tenant-Id") String tenant, @RequestParam long leadSeconds,
            @RequestParam(required = false) String after, @RequestParam(defaultValue = "20") int pageSize) {
        return gate.read("processor", "findExpiring", tenant, () -> processor.expiring(tenant, leadSeconds, after, pageSize));
    }

    private static boolean has(String value, String word) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(word);
    }

    private static Map<String, Object> outcome(String outcome, Long limitMinor) {
        return limitMinor == null ? Map.of("outcome", outcome) : Map.of("outcome", outcome, "limitMinor", limitMinor);
    }
}
