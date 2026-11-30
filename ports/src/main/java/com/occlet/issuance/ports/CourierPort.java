package com.occlet.issuance.ports;

/** The courier. Tracking events arrive as webhooks. */
public interface CourierPort {
    /** DISPATCH, REDISPATCH or DESTROY. Returns the tracking reference. */
    String operation(String idempotencyKey, String op, String cardId, String deliveryMethod, String addressRef);
}
