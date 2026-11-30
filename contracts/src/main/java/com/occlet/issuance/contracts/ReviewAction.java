package com.occlet.issuance.contracts;

/** Every action a pending decision can take. New values are only ever appended. */
public enum ReviewAction {
    APPROVE,
    REJECT,
    RETRY,
    CANCEL,
    CLEAR,
    HOLD,
    APPROVE_LIMIT,
    OFFER_LOWER_LIMIT,
    REQUEST_INFO,
    ACCEPT,
    DECLINE,
    PROVIDE_INFO,
    START,
    PIN_SET,
    SAVE,
    SKIP,
    CONSENT,
    CONTINUE,
    FOUND,
    NOT_FOUND,
    ALL_MINE,
    REPORT_UNKNOWN,
    RETURN_TO_CUSTOMER,
    DESTROY,
    NOTHING,
    REPLACEMENT,
    REISSUE,
    OTP_VERIFIED,
    OTP_WRONG;

    /** Actions that approve something, which the person who raised a request may not take. */
    public boolean approves() {
        return this == APPROVE || this == CLEAR || this == APPROVE_LIMIT || this == OFFER_LOWER_LIMIT;
    }
}
