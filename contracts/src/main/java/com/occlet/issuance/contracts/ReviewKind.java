package com.occlet.issuance.contracts;

import static com.occlet.issuance.contracts.ReviewAction.ACCEPT;
import static com.occlet.issuance.contracts.ReviewAction.ALL_MINE;
import static com.occlet.issuance.contracts.ReviewAction.APPROVE;
import static com.occlet.issuance.contracts.ReviewAction.APPROVE_LIMIT;
import static com.occlet.issuance.contracts.ReviewAction.CANCEL;
import static com.occlet.issuance.contracts.ReviewAction.CLEAR;
import static com.occlet.issuance.contracts.ReviewAction.CONSENT;
import static com.occlet.issuance.contracts.ReviewAction.CONTINUE;
import static com.occlet.issuance.contracts.ReviewAction.DECLINE;
import static com.occlet.issuance.contracts.ReviewAction.DESTROY;
import static com.occlet.issuance.contracts.ReviewAction.FOUND;
import static com.occlet.issuance.contracts.ReviewAction.HOLD;
import static com.occlet.issuance.contracts.ReviewAction.NOTHING;
import static com.occlet.issuance.contracts.ReviewAction.NOT_FOUND;
import static com.occlet.issuance.contracts.ReviewAction.OFFER_LOWER_LIMIT;
import static com.occlet.issuance.contracts.ReviewAction.OTP_VERIFIED;
import static com.occlet.issuance.contracts.ReviewAction.OTP_WRONG;
import static com.occlet.issuance.contracts.ReviewAction.PIN_SET;
import static com.occlet.issuance.contracts.ReviewAction.PROVIDE_INFO;
import static com.occlet.issuance.contracts.ReviewAction.REISSUE;
import static com.occlet.issuance.contracts.ReviewAction.REJECT;
import static com.occlet.issuance.contracts.ReviewAction.REPLACEMENT;
import static com.occlet.issuance.contracts.ReviewAction.REPORT_UNKNOWN;
import static com.occlet.issuance.contracts.ReviewAction.REQUEST_INFO;
import static com.occlet.issuance.contracts.ReviewAction.RETRY;
import static com.occlet.issuance.contracts.ReviewAction.RETURN_TO_CUSTOMER;
import static com.occlet.issuance.contracts.ReviewAction.SAVE;
import static com.occlet.issuance.contracts.ReviewAction.SKIP;
import static com.occlet.issuance.contracts.ReviewAction.START;

import java.util.List;

/**
 * Every pause that waits for a person, with who decides and what they may do. The update validator
 * enforces both. New kinds are only ever appended.
 */
public enum ReviewKind {
    /** KYC returned "needs review", or a physical request asks at every decision. */
    KYC_REVIEW(Actor.OPERATOR, List.of(APPROVE, REJECT), RejectReasons.KYC),
    /** The processor confirmation did not arrive in time. A late confirmation also clears it. */
    CONFIRMATION_TIMEOUT(Actor.OPERATOR, List.of(APPROVE, REJECT), List.of()),
    /** A step ran out of retries, or a partner did not answer in time. */
    RETRIES_EXHAUSTED(Actor.OPERATOR, List.of(RETRY, CANCEL), List.of()),
    SANCTIONS_REVIEW(Actor.OPERATOR, List.of(CLEAR, REJECT), RejectReasons.SANCTIONS),
    FRAUD_REVIEW(Actor.OPERATOR, List.of(CLEAR, HOLD, REJECT), RejectReasons.FRAUD),
    FRAUD_HOLD(Actor.OPERATOR, List.of(CLEAR, REJECT), RejectReasons.FRAUD),
    CREDIT_DECISION(Actor.OPERATOR, List.of(APPROVE_LIMIT, OFFER_LOWER_LIMIT, REJECT), RejectReasons.CREDIT),
    LIMIT_OFFER(Actor.CUSTOMER, List.of(ACCEPT, DECLINE), List.of()),
    FINAL_DECISION(Actor.OPERATOR, List.of(APPROVE, REJECT, REQUEST_INFO), RejectReasons.FINAL),
    MORE_INFO(Actor.CUSTOMER, List.of(PROVIDE_INFO), List.of()),
    ELIGIBILITY_REVIEW(Actor.OPERATOR, List.of(APPROVE, REJECT), RejectReasons.ELIGIBILITY),
    BUREAU_REJECTED(Actor.OPERATOR, List.of(RETRY, CANCEL), List.of()),
    PRODUCTION_FAILING(Actor.OPERATOR, List.of(RETRY, CANCEL), List.of()),
    ACTIVATION(Actor.CUSTOMER, List.of(START), List.of()),
    /** Filled by the API after it checks the code with the OTP service. The code never enters history. */
    OTP_ENTRY(Actor.SYSTEM, List.of(OTP_VERIFIED, OTP_WRONG), List.of()),
    OTP_LOCKED(Actor.OPERATOR, List.of(RETRY, CANCEL), List.of()),
    PIN_ENTRY(Actor.CUSTOMER, List.of(PIN_SET), List.of()),
    CONTROLS(Actor.CUSTOMER, List.of(SAVE, SKIP), List.of()),
    CREDIT_OTP_CONSENT(Actor.CUSTOMER, List.of(CONSENT, DECLINE), List.of()),
    RENEWAL_OFFER(Actor.CUSTOMER, List.of(CONTINUE, DECLINE), List.of()),
    CASE_FOUND(Actor.CUSTOMER, List.of(FOUND, NOT_FOUND), List.of()),
    CASE_TRANSACTIONS(Actor.CUSTOMER, List.of(ALL_MINE, REPORT_UNKNOWN), List.of()),
    CASE_CAPTURED(Actor.OPERATOR, List.of(RETURN_TO_CUSTOMER, DESTROY), List.of()),
    CASE_NEXT(Actor.CUSTOMER, List.of(NOTHING, REPLACEMENT, REISSUE), List.of());

    private final Actor actor;
    private final List<ReviewAction> actions;
    private final List<String> rejectReasons;

    ReviewKind(Actor actor, List<ReviewAction> actions, List<String> rejectReasons) {
        this.actor = actor;
        this.actions = actions;
        this.rejectReasons = rejectReasons;
    }

    public Actor actor() {
        return actor;
    }

    public List<ReviewAction> actions() {
        return actions;
    }

    /** Reason codes accepted with REJECT on physical journeys. Empty means no reason is required. */
    public List<String> rejectReasons() {
        return rejectReasons;
    }

    public boolean allows(ReviewAction action) {
        return actions.contains(action);
    }
}
