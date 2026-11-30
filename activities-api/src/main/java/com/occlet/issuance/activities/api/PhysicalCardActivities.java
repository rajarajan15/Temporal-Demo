package com.occlet.issuance.activities.api;

import com.occlet.issuance.contracts.CardInfo;
import com.occlet.issuance.contracts.CardRef;
import com.occlet.issuance.contracts.CheckResult;
import com.occlet.issuance.contracts.ExpiringPage;
import com.occlet.issuance.contracts.PhysicalCardRequest;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import java.util.List;

/**
 * Activities for physical card journeys. Each one builds its key from the command, calls one port,
 * and maps the failure. Method names are activity type names: never rename one.
 */
@ActivityInterface
public interface PhysicalCardActivities {
    /** Step 9. Returns the missing items, empty when complete. Throws a business failure for an invalid product. */
    @ActivityMethod
    List<String> checkCompleteness(PhysicalCardRequest request);

    /** Step 10: one open application per customer, account and product. Params: customerRef, accountRef, productCode. */
    @ActivityMethod
    void registerApplication(StepCommand command);

    /** Frees the step 10 slot, as an undo or when the request ends. Param: registrationStep. */
    @ActivityMethod
    void releaseApplication(StepCommand command);

    /** Step 11. Params: accountRef, fundingType. */
    @ActivityMethod
    void checkAccount(StepCommand command);

    /**
     * A partner check. Param check: KYC, SANCTIONS, FRAUD, CREDIT, ELIGIBILITY or ADDRESS, with
     * customerRef, accountRef, incomeBand, requestedLimitMinor or addressRef as needed.
     */
    @ActivityMethod
    CheckResult runCheck(StepCommand command);

    /** Step 18. Params: customerRef, accountRef, fundingType, limitMinor. Returns the card account reference. */
    @ActivityMethod
    String setUpAccount(StepCommand command);

    /** Undo of step 18. Param: setupStep. */
    @ActivityMethod
    void closeAccount(StepCommand command);

    /** Step 19. Params: accountRef, amountMinor, waive. Returns the amount charged. */
    @ActivityMethod
    long chargeFee(StepCommand command);

    /** Undo of step 19. Param: chargeStep. */
    @ActivityMethod
    void reverseFee(StepCommand command);

    /** Settles a charged fee when the request closes. Param: chargeStep. */
    @ActivityMethod
    void settleFee(StepCommand command);

    /**
     * Step 20, P7, I8 and N7. Params: fundingType, productCode, customerRef, accountRef, and for a
     * change journey oldCardId and keepNumber.
     */
    @ActivityMethod
    CardRef createPhysicalCard(StepCommand command);

    /** Undo of card creation. Tolerates a creation that never happened. Param: creationStep. */
    @ActivityMethod
    void releaseCard(StepCommand command);

    /** A lifecycle operation on the card at the processor. Param op. Returns the card status afterwards. */
    @ActivityMethod
    String cardOperation(StepCommand command);

    @ActivityMethod
    CardInfo getCard(StepCommand command);

    /** Params: leadSeconds, after, pageSize. */
    @ActivityMethod
    ExpiringPage findExpiringCards(StepCommand command);

    /** Card bureau. Param op: ADD_TO_BATCH, SUBMIT, PACK or RECONCILE. Returns a reference or a count summary. */
    @ActivityMethod
    String bureau(StepCommand command);

    /**
     * Step 27: prepares chip and print data in chunks, heartbeating after each one. A retry after a
     * worker crash resumes from the last chunk recorded.
     */
    @ActivityMethod
    void preparePrintData(StepCommand command);

    /** Courier. Param op: DISPATCH, REDISPATCH or DESTROY. Returns the tracking reference. */
    @ActivityMethod
    String courier(StepCommand command);

    @ActivityMethod
    void sendOtp(StepCommand command);

    @ActivityMethod
    void resetOtp(StepCommand command);

    /** Params: template, customerRef. */
    @ActivityMethod
    void notifyCustomer(StepCommand command);
}
