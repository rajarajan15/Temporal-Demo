package com.occlet.issuance.contracts;

/** Stable failure type and reason codes. */
public final class ErrorTypes {
    public static final String TECHNICAL = "TECHNICAL";
    public static final String AMBIGUOUS = "AMBIGUOUS";
    public static final String TIMEOUT = "TIMEOUT";

    public static final String INVALID_REQUEST = "INVALID_REQUEST";
    public static final String INVALID_PRODUCT = "INVALID_PRODUCT";
    public static final String LIMIT_EXCEEDS_POLICY = "LIMIT_EXCEEDS_POLICY";
    public static final String UNKNOWN_BUSINESS_ERROR = "UNKNOWN_BUSINESS_ERROR";

    public static final String KYC_REJECTED = "KYC_REJECTED";
    public static final String KYC_NEEDS_REVIEW = "KYC_NEEDS_REVIEW";
    public static final String CONFIRMATION_TIMEOUT = "CONFIRMATION_TIMEOUT";
    public static final String RETRIES_EXHAUSTED = "RETRIES_EXHAUSTED";
    public static final String COMPENSATION_FAILED = "COMPENSATION_FAILED";
    public static final String REJECTED_BY_REVIEWER = "REJECTED_BY_REVIEWER";
    public static final String CANCELLED_BY_OPERATOR = "CANCELLED_BY_OPERATOR";
    public static final String CANCELLED_BY_REQUEST = "CANCELLED_BY_REQUEST";
    public static final String REPLACEMENT_FAILED = "REPLACEMENT_FAILED";

    /** Update rejections, returned to the caller before anything enters history. */
    public static final String NO_REVIEW_PENDING = "NO_REVIEW_PENDING";
    public static final String ACTION_NOT_ALLOWED = "ACTION_NOT_ALLOWED";
    public static final String CANNOT_CANCEL = "CANNOT_CANCEL";
    public static final String ALREADY_FINISHED = "ALREADY_FINISHED";
    // Physical journeys
    public static final String UNSUPPORTED_CARD_TYPE = "UNSUPPORTED_CARD_TYPE";
    public static final String ROLE_NOT_ALLOWED = "ROLE_NOT_ALLOWED";
    public static final String REASON_REQUIRED = "REASON_REQUIRED";
    public static final String SELF_APPROVAL_NOT_ALLOWED = "SELF_APPROVAL_NOT_ALLOWED";
    public static final String LIMIT_REQUIRED = "LIMIT_REQUIRED";
    public static final String INFO_NOT_PROVIDED = "INFO_NOT_PROVIDED";
    public static final String OFFER_DECLINED = "OFFER_DECLINED";
    public static final String OFFER_NOT_ANSWERED = "OFFER_NOT_ANSWERED";
    public static final String PARTNER_TIMEOUT = "PARTNER_TIMEOUT";
    public static final String BUREAU_REJECTED = "BUREAU_REJECTED";
    public static final String PRODUCTION_FAILED = "PRODUCTION_FAILED";
    public static final String DELIVERY_FAILED = "DELIVERY_FAILED";
    public static final String OTP_LOCKED = "OTP_LOCKED";
    public static final String NOT_ACTIVATED = "NOT_ACTIVATED";
    public static final String NOT_ACTIVATED_NO_CONSENT = "NOT_ACTIVATED_NO_CONSENT";
    public static final String SUPERSEDED_BY_RECOVERY = "SUPERSEDED_BY_RECOVERY";
    public static final String INVALID_CARD_STATE = "INVALID_CARD_STATE";
    public static final String CARD_NOT_FOUND = "CARD_NOT_FOUND";
    public static final String MOVED_TO_RECOVERY = "MOVED_TO_RECOVERY";
    public static final String RENEWAL_DECLINED = "RENEWAL_DECLINED";
    public static final String MISSING_ITEMS = "MISSING_ITEMS";

    private ErrorTypes() {}
}
