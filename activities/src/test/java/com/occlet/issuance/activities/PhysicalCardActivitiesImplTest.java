package com.occlet.issuance.activities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.occlet.issuance.activities.api.RequestScope;
import com.occlet.issuance.activities.api.StepCommand;
import com.occlet.issuance.contracts.CardType;
import com.occlet.issuance.contracts.CheckResult;
import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.FundingType;
import com.occlet.issuance.contracts.KycDecision;
import com.occlet.issuance.contracts.PhysicalCardRequest;
import com.occlet.issuance.ports.CoreBankingPort;
import com.occlet.issuance.ports.PortException;
import io.temporal.failure.ApplicationFailure;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PhysicalCardActivitiesImplTest {
    private final List<String> keys = new ArrayList<>();

    private final CoreBankingPort coreBanking = new CoreBankingPort() {
        @Override public void registerApplication(String key, String customerRef, String accountRef, String productCode) {
            keys.add(key);
            if ("taken".equals(accountRef)) {
                throw new PortException.Business("DUPLICATE_REQUEST");
            }
        }
        @Override public void releaseApplication(String key, String registrationKey) { keys.add(key + ">" + registrationKey); }
        @Override public void checkAccount(String key, String accountRef, String fundingType) { }
        @Override public CheckResult eligibility(String key, String c, String a) { return new CheckResult("ELIGIBLE", null); }
        @Override public CheckResult verifyAddress(String key, String addressRef) { return new CheckResult("VERIFIED", null); }
        @Override public String setUpCardAccount(String key, String c, String a, String f, long l) { return "acct"; }
        @Override public void closeCardAccount(String key, String setupKey) { }
        @Override public long chargeFee(String key, String accountRef, long amountMinor) { keys.add(key + "=" + amountMinor); return amountMinor; }
        @Override public void reverseFee(String key, String chargeKey) { }
        @Override public void settleFee(String key, String chargeKey) { }
    };

    private final PhysicalCardActivitiesImpl activities = new PhysicalCardActivitiesImpl(
            (key, customer) -> KycDecision.APPROVED, coreBanking, null, null, null, null, null, null, (k, t, c) -> { }, 0);

    private static final RequestScope SCOPE = new RequestScope("bank-a", "req-1");

    private static PhysicalCardRequest request(FundingType funding, String product, List<String> documents, Long limit) {
        return new PhysicalCardRequest("req-1", "bank-a", CardType.PHYSICAL, funding, product, "c", "a", "APP", null, "name-1",
                "address-1", "COURIER", "HIGH", limit, "KFS_V1", "CONSENT_V1", 1L, documents, DecisionMode.ASK, 0, null);
    }

    @Test
    void creditWithoutIncomeDeclarationIsIncompleteNotRejected() {
        assertEquals(List.of("INCOME_DECLARATION"),
                activities.checkCompleteness(request(FundingType.CREDIT, "PHYSICAL_CREDIT_STANDARD", List.of(), 100_000L)));
        assertEquals(List.of(), activities.checkCompleteness(request(FundingType.DEBIT, "PHYSICAL_DEBIT_STANDARD", List.of(), null)));
    }

    @Test
    void productMustMatchTheFundingType() {
        ApplicationFailure failure = assertThrows(ApplicationFailure.class, () ->
                activities.checkCompleteness(request(FundingType.DEBIT, "PHYSICAL_CREDIT_STANDARD", List.of(), null)));
        assertEquals(ErrorTypes.INVALID_PRODUCT, failure.getType());
        assertEquals(ErrorTypes.LIMIT_EXCEEDS_POLICY, assertThrows(ApplicationFailure.class, () -> activities.checkCompleteness(
                request(FundingType.CREDIT, "PHYSICAL_CREDIT_STANDARD", List.of("d"), 99_000_000L))).getType());
    }

    @Test
    void keysAreTenantRequestStepAndUndoTargetsTheOriginalStep() {
        activities.registerApplication(StepCommand.of(SCOPE, "checkDuplicates").with("accountRef", "a"));
        activities.releaseApplication(StepCommand.of(SCOPE, "releaseApplication").with("registrationStep", "checkDuplicates"));
        assertEquals(List.of("bank-a:req-1:checkDuplicates", "bank-a:req-1:releaseApplication>bank-a:req-1:checkDuplicates"), keys);
    }

    @Test
    void waivedFeeChargesNothing() {
        assertEquals(0, activities.chargeFee(StepCommand.of(SCOPE, "decideCharges").with("amountMinor", 19_900).with("waive", true)));
        assertEquals(19_900, activities.chargeFee(StepCommand.of(SCOPE, "consentToFee").with("amountMinor", 19_900)));
    }

    @Test
    void partnerRefusalIsANonRetryableBusinessFailure() {
        ApplicationFailure failure = assertThrows(ApplicationFailure.class, () ->
                activities.registerApplication(StepCommand.of(SCOPE, "checkDuplicates").with("accountRef", "taken")));
        assertEquals("DUPLICATE_REQUEST", failure.getType());
        assertEquals(true, failure.isNonRetryable());
    }
}
