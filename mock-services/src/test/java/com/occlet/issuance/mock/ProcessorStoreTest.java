package com.occlet.issuance.mock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** The processor as temporary owner of physical card state (A17): it refuses invalid moves. */
class ProcessorStoreTest {
    private final ProcessorStore store = new ProcessorStore();

    private String activeCard(String request) {
        String id = store.createPhysical("bank-a:" + request + ":reserveCardNumber",
                Map.of("fundingType", "DEBIT", "productCode", "PHYSICAL_DEBIT_STANDARD", "customerRef", "c-1", "accountRef", "a-1"))
                .cardId();
        for (String status : new String[] {"IN_PRODUCTION", "PRODUCED", "SHIPPED", "DELIVERED"}) {
            store.operate("bank-a", id, "STATUS", Map.of("status", status));
        }
        store.operate("bank-a", id, "ACTIVATE", Map.of());
        return id;
    }

    private static String code(Runnable call) {
        return assertThrows(MockException.class, call::run).code();
    }

    @Test
    void cardMovesOnlyAlongTheSpecTable() {
        String id = store.createPhysical("bank-a:r1:reserveCardNumber", Map.of("fundingType", "DEBIT")).cardId();
        assertEquals("CREATED", store.view("bank-a", id).status());
        assertEquals("INVALID_CARD_STATE", code(() -> store.operate("bank-a", id, "ACTIVATE", Map.of())));
        assertEquals("INVALID_CARD_STATE", code(() -> store.operate("bank-a", id, "STATUS", Map.of("status", "DELIVERED"))));
        assertEquals("r1", store.view("bank-a", id).originRequestId());
    }

    @Test
    void hotlistedCardIsNeverUnlocked() {
        String id = activeCard("r2");
        assertEquals("TEMP_LOCKED", store.operate("bank-a", id, "LOCK", Map.of()));
        assertEquals("ACTIVE", store.operate("bank-a", id, "UNLOCK", Map.of()));
        assertEquals("BLOCKED", store.operate("bank-a", id, "HOTLIST", Map.of()));
        assertEquals("INVALID_CARD_STATE", code(() -> store.operate("bank-a", id, "UNLOCK", Map.of())));
        // Repeating a completed move changes nothing.
        assertEquals("BLOCKED", store.operate("bank-a", id, "HOTLIST", Map.of()));
    }

    @Test
    void aCardIsReplacedOnlyOnceUntilTheReplacementIsReleased() {
        String old = activeCard("r3");
        String first = store.createPhysical("bank-a:r4:createReplacementRecord", Map.of("oldCardId", old, "keepNumber", "true")).cardId();
        assertEquals(first, store.view("bank-a", old).replacedBy());
        assertEquals(2, store.view("bank-a", first).sequence());
        assertEquals("INVALID_CARD_STATE", code(() ->
                store.createPhysical("bank-a:r5:createNewCard", Map.of("oldCardId", old))));
        store.releasePhysical("bank-a", "bank-a:r4:createReplacementRecord");
        assertNull(store.view("bank-a", old).replacedBy());
        assertEquals("CLOSED", store.view("bank-a", first).status());
    }

    @Test
    void firstUseIsApprovedOnlyForAnActiveCardWithAPin() {
        String id = activeCard("r6");
        ProcessorStore.Authorisation noPin = store.firstUse("bank-a", id);
        assertFalse(noPin.approved());
        assertEquals("PIN_NOT_SET", noPin.reason());
        store.operate("bank-a", id, "PIN_SET", Map.of());
        assertTrue(store.firstUse("bank-a", id).approved());
        assertTrue(store.view("bank-a", id).used());
    }

    @Test
    void expiringCardsAreListedForRenewal() {
        String id = activeCard("r7");
        assertTrue(store.expiring("bank-a", 3600, null, 10).cards().isEmpty());
        store.expireSoon("bank-a", id, 600);
        assertEquals(id, store.expiring("bank-a", 3600, null, 10).cards().get(0).cardId());
    }

    @Test
    void aClosedCardStillSyncsItsStatusButNothingElse() {
        String id = activeCard("r10");
        assertEquals("CLOSED", store.operate("bank-a", id, "CLOSE", Map.of()));
        assertEquals("CLOSED", store.operate("bank-a", id, "NETWORK_SYNC", Map.of()));
        assertEquals("INVALID_CARD_STATE", code(() -> store.operate("bank-a", id, "SAVE_CONTROLS", Map.of())));
    }

    @Test
    void virtualCardsAreNotReadAsPhysical() {
        String id = store.create("bank-a:v1:createCard", "VIRTUAL_STANDARD").cardId();
        assertEquals("NOT_A_PHYSICAL_CARD", code(() -> store.view("bank-a", id)));
        assertEquals("CARD_NOT_FOUND", code(() -> store.view("bank-b", id)));
    }

    @Test
    void partnerEventsFollowTheOrderOfAnOrder() {
        PartnerStore partners = new PartnerStore("246810", 3);
        assertTrue(partners.next("bank-a", "r8").isEmpty());
        partners.bureau("bank-a:r8:submitToBureau-1", "SUBMIT", "card_X", Map.of());
        assertEquals("EVENT_NOT_POSSIBLE_NOW", code(() -> partners.happen("bank-a", "r8", "CARD_PRODUCED")));
        partners.happen("bank-a", "r8", "BUREAU_ACCEPTED");
        assertEquals("submitToBureau-1", partners.happen("bank-a", "r8", "CARD_PRODUCED").ref());
        assertEquals("ordered=1;produced=1;failed=0", partners.bureau("bank-a:r8:reconcileBatch", "RECONCILE", "card_X", Map.of()));
    }

    @Test
    void otpLocksAfterTheAllowedAttemptsUntilReset() {
        PartnerStore partners = new PartnerStore("246810", 3);
        partners.sendOtp("bank-a:r9:verifyCustomer-otp-1");
        assertEquals(2, partners.verifyOtp("bank-a", "r9", "000000").attemptsLeft());
        partners.verifyOtp("bank-a", "r9", "000000");
        assertTrue(partners.verifyOtp("bank-a", "r9", "000000").locked());
        assertFalse(partners.verifyOtp("bank-a", "r9", "246810").verified());
        partners.resetOtp("bank-a:r9:reset");
        partners.sendOtp("bank-a:r9:verifyCustomer-otp-2");
        assertTrue(partners.verifyOtp("bank-a", "r9", "246810").verified());
    }

    @Test
    void secondOpenApplicationForTheSameAccountAndProductIsADuplicate() {
        PartnerStore partners = new PartnerStore("246810", 3);
        partners.registerApplication("bank-a:a:checkDuplicates", "cust", "acc", "P");
        partners.registerApplication("bank-a:a:checkDuplicates", "cust", "acc", "P");
        assertEquals("DUPLICATE_REQUEST", code(() -> partners.registerApplication("bank-a:b:checkDuplicates", "cust", "acc", "P")));
        partners.releaseApplication("bank-a:a:checkDuplicates");
        partners.registerApplication("bank-a:b:checkDuplicates", "cust", "acc", "P");
    }
}
