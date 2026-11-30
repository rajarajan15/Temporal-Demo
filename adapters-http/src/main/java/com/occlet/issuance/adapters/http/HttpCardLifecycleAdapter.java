package com.occlet.issuance.adapters.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.occlet.issuance.contracts.CardInfo;
import com.occlet.issuance.contracts.CardRef;
import com.occlet.issuance.contracts.ExpiringPage;
import com.occlet.issuance.ports.CardLifecyclePort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class HttpCardLifecycleAdapter implements CardLifecyclePort {
    private final JsonHttpClient client;

    public HttpCardLifecycleAdapter(JsonHttpClient client) {
        this.client = client;
    }

    @Override
    public CardRef create(String key, Map<String, String> attributes) {
        JsonNode response = client.post("/processor/physical-cards", key, new LinkedHashMap<>(attributes));
        return new CardRef(Bodies.text(response, "cardId"), Bodies.text(response, "token"));
    }

    @Override
    public void release(String key, String creationKey) {
        client.post("/processor/physical-cards/release", key, Bodies.of("creationKey", creationKey));
    }

    @Override
    public String operate(String key, String cardId, String op, Map<String, String> params) {
        Map<String, Object> body = new LinkedHashMap<>(params == null ? Map.of() : params);
        return Bodies.text(client.post("/processor/cards/" + Bodies.segment(cardId) + "/ops/" + Bodies.segment(op), key, body),
                "status");
    }

    @Override
    public CardInfo get(String tenantId, String cardId) {
        return Bodies.card(client.get("/processor/cards/" + Bodies.segment(cardId), tenantId));
    }

    @Override
    public ExpiringPage findExpiring(String tenantId, long leadSeconds, String afterCardId, int pageSize) {
        String query = "?leadSeconds=" + leadSeconds + "&pageSize=" + pageSize
                + (afterCardId == null ? "" : "&after=" + Bodies.segment(afterCardId));
        JsonNode response = client.get("/processor/expiring" + query, tenantId);
        List<CardInfo> cards = new ArrayList<>();
        for (JsonNode card : response.path("cards")) {
            cards.add(Bodies.card(card));
        }
        return new ExpiringPage(cards, Bodies.optionalText(response, "nextCursor"));
    }
}
