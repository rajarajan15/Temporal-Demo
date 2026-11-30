package com.occlet.issuance.contracts;

/**
 * The answer of a partner check: KYC, sanctions, fraud, credit, eligibility or address.
 *
 * @param outcome for example APPROVED, NEEDS_REVIEW, REJECTED, CLEAR, POSSIBLE_MATCH, LOW, ELEVATED,
 *     APPROVE, LOWER, DECLINE, ELIGIBLE, NOT_ELIGIBLE, VERIFIED, UNVERIFIED
 * @param limitMinor credit only: the limit the assessment supports
 */
public record CheckResult(String outcome, Long limitMinor) {}
