package com.occlet.issuance.adapters.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.occlet.issuance.contracts.CardInfo;
import com.occlet.issuance.contracts.CheckResult;
import com.occlet.issuance.ports.PortException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Small helpers shared by the adapters. */
final class Bodies {
    private Bodies() {}

    /** A request body from key-value pairs, leaving out null values. */
    static Map<String, Object> of(Object... pairs) {
        Map<String, Object> body = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                body.put((String) pairs[i], pairs[i + 1]);
            }
        }
        return body;
    }

    static String text(JsonNode node, String field) {
        String value = node.path(field).asText("");
        if (value.isEmpty()) {
            throw new PortException.Technical("MALFORMED_RESPONSE");
        }
        return value;
    }

    static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    static CheckResult check(JsonNode node) {
        JsonNode limit = node.get("limitMinor");
        return new CheckResult(text(node, "outcome"), limit == null || limit.isNull() ? null : limit.asLong());
    }

    static CardInfo card(JsonNode node) {
        JsonNode expires = node.get("expiresAtMillis");
        JsonNode used = node.get("used");
        JsonNode sequence = node.get("sequence");
        return new CardInfo(
                text(node, "cardId"),
                text(node, "status"),
                optionalText(node, "fundingType"),
                optionalText(node, "productCode"),
                optionalText(node, "customerRef"),
                optionalText(node, "accountRef"),
                optionalText(node, "originRequestId"),
                expires == null || expires.isNull() ? null : expires.asLong(),
                optionalText(node, "pinState"),
                optionalText(node, "replacedBy"),
                optionalText(node, "replaces"),
                used != null && used.asBoolean(),
                optionalText(node, "controls"),
                sequence == null || sequence.isNull() ? null : sequence.asInt());
    }

    static String segment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
