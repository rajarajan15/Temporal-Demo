package com.occlet.issuance.ports;

import com.occlet.issuance.contracts.CardInfo;
import com.occlet.issuance.contracts.CardRef;
import com.occlet.issuance.contracts.ExpiringPage;
import java.util.Map;

/**
 * Physical card lifecycle at the processor, which owns current card state until a card service
 * exists (amendment A17). It refuses invalid transitions with INVALID_CARD_STATE.
 */
public interface CardLifecyclePort {
    CardRef create(String idempotencyKey, Map<String, String> attributes);

    /** Cancels whatever the creation key produced, and blocks a late creation. */
    void release(String idempotencyKey, String creationKey);

    /** Returns the card status after the operation. */
    String operate(String idempotencyKey, String cardId, String op, Map<String, String> params);

    CardInfo get(String tenantId, String cardId);

    ExpiringPage findExpiring(String tenantId, long leadSeconds, String afterCardId, int pageSize);
}
