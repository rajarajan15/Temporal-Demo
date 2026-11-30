package com.occlet.issuance.adapters.http;

import com.occlet.issuance.contracts.CheckResult;
import com.occlet.issuance.ports.CoreBankingPort;

public final class HttpCoreBankingAdapter implements CoreBankingPort {
    private final JsonHttpClient client;

    public HttpCoreBankingAdapter(JsonHttpClient client) {
        this.client = client;
    }

    @Override
    public void registerApplication(String key, String customerRef, String accountRef, String productCode) {
        client.post("/core-banking/applications", key, Bodies.of("customerRef", customerRef,
                "accountRef", accountRef, "productCode", productCode));
    }

    @Override
    public void releaseApplication(String key, String registrationKey) {
        client.post("/core-banking/applications/release", key, Bodies.of("registrationKey", registrationKey));
    }

    @Override
    public void checkAccount(String key, String accountRef, String fundingType) {
        client.post("/core-banking/accounts/check", key, Bodies.of("accountRef", accountRef, "fundingType", fundingType));
    }

    @Override
    public CheckResult eligibility(String key, String customerRef, String accountRef) {
        return Bodies.check(client.post("/core-banking/eligibility", key,
                Bodies.of("customerRef", customerRef, "accountRef", accountRef)));
    }

    @Override
    public CheckResult verifyAddress(String key, String addressRef) {
        return Bodies.check(client.post("/core-banking/addresses/verify", key, Bodies.of("addressRef", addressRef)));
    }

    @Override
    public String setUpCardAccount(String key, String customerRef, String accountRef, String fundingType, long limitMinor) {
        return Bodies.text(client.post("/core-banking/card-accounts", key, Bodies.of("customerRef", customerRef,
                "accountRef", accountRef, "fundingType", fundingType, "limitMinor", limitMinor)), "accountId");
    }

    @Override
    public void closeCardAccount(String key, String setupKey) {
        client.post("/core-banking/card-accounts/close", key, Bodies.of("setupKey", setupKey));
    }

    @Override
    public long chargeFee(String key, String accountRef, long amountMinor) {
        return client.post("/core-banking/fees", key, Bodies.of("accountRef", accountRef, "amountMinor", amountMinor))
                .path("chargedMinor").asLong();
    }

    @Override
    public void reverseFee(String key, String chargeKey) {
        client.post("/core-banking/fees/reverse", key, Bodies.of("chargeKey", chargeKey));
    }

    @Override
    public void settleFee(String key, String chargeKey) {
        client.post("/core-banking/fees/settle", key, Bodies.of("chargeKey", chargeKey));
    }
}
