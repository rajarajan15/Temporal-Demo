package com.occlet.issuance.adapters.http;

import com.occlet.issuance.ports.BureauPort;
import com.occlet.issuance.ports.CourierPort;
import com.occlet.issuance.ports.OtpPort;
import java.util.LinkedHashMap;
import java.util.Map;

/** Card bureau, courier and OTP calls. */
public final class HttpFulfilmentAdapter implements BureauPort, CourierPort, OtpPort {
    private final JsonHttpClient client;

    public HttpFulfilmentAdapter(JsonHttpClient client) {
        this.client = client;
    }

    @Override
    public String operation(String key, String op, String cardId, Map<String, String> params) {
        Map<String, Object> body = new LinkedHashMap<>(params == null ? Map.of() : params);
        body.put("op", op);
        body.put("cardId", cardId);
        return Bodies.text(client.post("/bureau/orders", key, body), "result");
    }

    @Override
    public void printDataChunk(String key, String cardId, int chunk) {
        client.post("/bureau/print-data", key, Bodies.of("cardId", cardId, "chunk", chunk));
    }

    @Override
    public String operation(String key, String op, String cardId, String deliveryMethod, String addressRef) {
        return Bodies.text(client.post("/courier/shipments", key, Bodies.of("op", op, "cardId", cardId,
                "deliveryMethod", deliveryMethod, "addressRef", addressRef)), "trackingRef");
    }

    @Override
    public void send(String key) {
        client.post("/otp/send", key, Map.of());
    }

    @Override
    public void reset(String key) {
        client.post("/otp/reset", key, Map.of());
    }
}
