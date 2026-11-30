package com.occlet.issuance.contracts;

import java.util.List;

/** Rejection reason codes, shown to the customer in plain words (spec step 17: reasons in writing). */
public final class RejectReasons {
    public static final List<String> KYC = List.of("KYC_INCOMPLETE", "KYC_DOCUMENTS_INVALID", "KYC_OUTDATED");
    public static final List<String> SANCTIONS = List.of("SANCTIONS_MATCH", "SCREENING_UNRESOLVED");
    public static final List<String> FRAUD = List.of("FRAUD_RISK", "IDENTITY_MISMATCH");
    public static final List<String> CREDIT = List.of("INSUFFICIENT_INCOME", "POOR_REPAYMENT_HISTORY", "CREDIT_POLICY_NOT_MET");
    public static final List<String> FINAL = List.of("POLICY_NOT_MET", "DOCUMENTS_INVALID", "KYC_INCOMPLETE", "FRAUD_RISK",
            "INSUFFICIENT_INCOME");
    public static final List<String> ELIGIBILITY = List.of("ACCOUNT_NOT_IN_GOOD_STANDING", "KYC_OUTDATED", "TOO_MANY_REISSUES",
            "FRAUD_RISK");

    private RejectReasons() {}
}
