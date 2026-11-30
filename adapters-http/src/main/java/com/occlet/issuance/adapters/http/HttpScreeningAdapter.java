package com.occlet.issuance.adapters.http;

import com.occlet.issuance.contracts.CheckResult;
import com.occlet.issuance.ports.CreditPort;
import com.occlet.issuance.ports.ScreeningPort;

/** Screening and credit bureau calls. */
public final class HttpScreeningAdapter implements ScreeningPort, CreditPort {
    private final JsonHttpClient client;

    public HttpScreeningAdapter(JsonHttpClient client) {
        this.client = client;
    }

    @Override
    public CheckResult sanctions(String key, String customerRef) {
        return Bodies.check(client.post("/screening/sanctions", key, Bodies.of("customerRef", customerRef)));
    }

    @Override
    public CheckResult fraud(String key, String customerRef, String accountRef) {
        return Bodies.check(client.post("/screening/fraud", key, Bodies.of("customerRef", customerRef, "accountRef", accountRef)));
    }

    @Override
    public CheckResult assess(String key, String customerRef, String incomeBand, long requestedLimitMinor) {
        return Bodies.check(client.post("/credit/assessments", key, Bodies.of("customerRef", customerRef,
                "incomeBand", incomeBand, "requestedLimitMinor", requestedLimitMinor)));
    }
}
