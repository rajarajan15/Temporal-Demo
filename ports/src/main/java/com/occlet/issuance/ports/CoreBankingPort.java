package com.occlet.issuance.ports;

import com.occlet.issuance.contracts.CheckResult;

/** The bank's core system: accounts, applications, card accounts and fees. References only. */
public interface CoreBankingPort {
    /** Refuses a second open application for the same customer, account and product (DUPLICATE_REQUEST). */
    void registerApplication(String idempotencyKey, String customerRef, String accountRef, String productCode);

    void releaseApplication(String idempotencyKey, String registrationKey);

    /** Debit needs an active savings or current account (ACCOUNT_INELIGIBLE otherwise). */
    void checkAccount(String idempotencyKey, String accountRef, String fundingType);

    /** ELIGIBLE or NOT_ELIGIBLE: account in good standing and KYC current. */
    CheckResult eligibility(String idempotencyKey, String customerRef, String accountRef);

    /** VERIFIED or UNVERIFIED. */
    CheckResult verifyAddress(String idempotencyKey, String addressRef);

    /** Debit links the account; credit opens a card account with a billing cycle. */
    String setUpCardAccount(String idempotencyKey, String customerRef, String accountRef, String fundingType, long limitMinor);

    void closeCardAccount(String idempotencyKey, String setupKey);

    long chargeFee(String idempotencyKey, String accountRef, long amountMinor);

    void reverseFee(String idempotencyKey, String chargeKey);

    void settleFee(String idempotencyKey, String chargeKey);
}
