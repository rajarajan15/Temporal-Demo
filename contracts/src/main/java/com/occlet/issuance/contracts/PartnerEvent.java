package com.occlet.issuance.contracts;

/**
 * An asynchronous event from the card bureau, courier or processor. {@code ref} names the order it
 * answers (for example "submitToBureau-2"), so a late event for an earlier order is not mistaken for
 * the current one. {@code detail} is a short code, such as a decline reason.
 */
public record PartnerEvent(String eventId, String source, String type, String cardId, String ref, String detail) {
    public static final String BUREAU_ACCEPTED = "BUREAU_ACCEPTED";
    public static final String BUREAU_REJECTED = "BUREAU_REJECTED";
    public static final String CARD_PRODUCED = "CARD_PRODUCED";
    public static final String QC_FAILED = "QC_FAILED";
    public static final String DISPATCHED = "DISPATCHED";
    public static final String DELIVERED = "DELIVERED";
    public static final String DELIVERY_FAILED = "DELIVERY_FAILED";
    public static final String RETURNED = "RETURNED";
    public static final String FIRST_USE_APPROVED = "FIRST_USE_APPROVED";
    public static final String FIRST_USE_DECLINED = "FIRST_USE_DECLINED";
}
