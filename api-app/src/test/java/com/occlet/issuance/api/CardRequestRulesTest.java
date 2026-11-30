package com.occlet.issuance.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.occlet.issuance.contracts.Actor;
import com.occlet.issuance.contracts.CardType;
import com.occlet.issuance.contracts.FundingType;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

/** Request rules that refuse before anything reaches Temporal, so no client or workflow is needed. */
class CardRequestRulesTest {
    private static IssuanceProperties properties(boolean virtualEnabled) {
        return new IssuanceProperties("q", Map.of("bank-a", new IssuanceProperties.Tenant(10, null)), null,
                new IssuanceProperties.CardTypes(virtualEnabled), null);
    }

    private static CardRequestController.CreateCardBody body(CardType type, Boolean consent) {
        return new CardRequestController.CreateCardBody(type, "PHYSICAL_DEBIT_STANDARD", "customer-1", "account-1", 50_000L,
                FundingType.DEBIT, "APP", null, "name-1", "address-1", "COURIER", null, null, "TERMS_V1", consent, "CONSENT_V1",
                List.of(), null, 0);
    }

    @SuppressWarnings("unchecked")
    private static String code(ResponseEntity<?> response) {
        return ((Map<String, String>) response.getBody()).get("code");
    }

    @Test
    void virtualAndAgenticCardsAreRefusedWhileVirtualIsSwitchedOff() {
        CardRequestController controller = new CardRequestController(null, null, properties(false), null, null);
        assertEquals("UNSUPPORTED_CARD_TYPE", code(controller.create("bank-a", "k1", body(CardType.VIRTUAL, true))));
        assertEquals("UNSUPPORTED_CARD_TYPE", code(controller.create("bank-a", "k2", body(CardType.AGENTIC, true))));
    }

    @Test
    void consentIsNeverAssumed() {
        CardRequestController controller = new CardRequestController(null, null, properties(false), null, null);
        assertEquals("CONSENT_REQUIRED", code(controller.create("bank-a", "k3", body(CardType.PHYSICAL, false))));
        assertEquals("CONSENT_REQUIRED", code(controller.create("bank-a", "k4", body(CardType.PHYSICAL, null))));
    }

    @Test
    void staffAssistedRequestsMustNameTheRaiserAndKeysStayShort() {
        CardRequestController controller = new CardRequestController(null, null, properties(false), null, null);
        CardRequestController.CreateCardBody branch = new CardRequestController.CreateCardBody(CardType.PHYSICAL,
                "PHYSICAL_DEBIT_STANDARD", "customer-1", "account-1", null, FundingType.DEBIT, "BRANCH", null, "name-1", "address-1",
                "COURIER", null, null, "TERMS_V1", true, "CONSENT_V1", List.of(), null, 0);
        assertEquals("INVALID_REQUEST", code(controller.create("bank-a", "k5", branch)));
        assertEquals("INVALID_REQUEST", code(controller.create("bank-a", "k".repeat(49), body(CardType.PHYSICAL, true))));
    }

    @Test
    void onlyTheApiSpeaksAsSystem() {
        assertEquals("ROLE_NOT_ALLOWED", code(CardRequestController.invalidDecision(
                new ReviewDecision(ReviewAction.OTP_VERIFIED, "someone"), null)));
        assertEquals("ROLE_NOT_ALLOWED", code(CardRequestController.invalidDecision(
                new ReviewDecision(ReviewAction.APPROVE, "someone", Actor.SYSTEM, null, null, null, null), null)));
        assertEquals("INVALID_REQUEST", code(CardRequestController.invalidDecision(
                new ReviewDecision(ReviewAction.SAVE, "c", Actor.CUSTOMER, null, null, "ATM; DROP", null), null)));
        assertNull(CardRequestController.invalidDecision(
                new ReviewDecision(ReviewAction.SAVE, "c", Actor.CUSTOMER, null, null, "DOMESTIC_ATM,ONLINE", null), null));
    }

    @Test
    void atmCaseIdsAreStableAndHoldNoDigitRuns() {
        String id = WebhookController.caseIdFor("evt_12345678-1234-1234-1234-123456789012");
        assertEquals(id, WebhookController.caseIdFor("evt_12345678-1234-1234-1234-123456789012"));
        assertTrue(id.startsWith("atm-"));
        assertFalse(id.matches(".*\\d.*"));
        assertTrue(ApiResponses.isSafeReference(id));
    }
}
