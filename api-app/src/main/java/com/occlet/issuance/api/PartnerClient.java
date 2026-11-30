package com.occlet.issuance.api;

import java.util.List;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * The API's own small client for two temporary reads (no ports or adapters, so the API stays
 * independent of the worker side):
 *
 * <ul>
 *   <li>Current card state, owned by the processor until a card service exists (amendment A17).
 *   <li>OTP checks, so the code is never sent into a workflow (amendment A18).
 * </ul>
 */
@Component
class PartnerClient {
    private final RestClient http;

    /** The partner said no, with a code; or could not be reached (code PARTNER_UNAVAILABLE). */
    static final class PartnerException extends RuntimeException {
        final int status;
        final String code;

        PartnerException(int status, String code) {
            super(code, null, false, false);
            this.status = status;
            this.code = code;
        }
    }

    PartnerClient(IssuanceProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        this.http = RestClient.builder().baseUrl(properties.partnersBaseUrl()).requestFactory(factory).build();
    }

    Map<String, Object> card(String tenant, String cardId) {
        return call(() -> http.get().uri("/processor/cards/{id}", cardId).header("X-Tenant-Id", tenant).retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {}));
    }

    List<Map<String, Object>> customerCards(String tenant, String customerRef) {
        return call(() -> http.get().uri(b -> b.path("/processor/customer-cards").queryParam("customerRef", customerRef).build())
                .header("X-Tenant-Id", tenant).retrieve()
                .body(new ParameterizedTypeReference<List<Map<String, Object>>>() {}));
    }

    record OtpResult(boolean verified, int attemptsLeft, boolean locked) {}

    OtpResult verifyOtp(String tenant, String requestId, String code) {
        return call(() -> http.post().uri("/otp/verify")
                .body(Map.of("tenantId", tenant, "requestId", requestId, "code", code))
                .retrieve().body(OtpResult.class));
    }

    private static <T> T call(java.util.function.Supplier<T> request) {
        try {
            return request.get();
        } catch (RestClientResponseException answered) {
            HttpStatusCode status = answered.getStatusCode();
            String body = answered.getResponseBodyAsString();
            String code = body != null && body.contains("\"code\"")
                    ? body.replaceAll("(?s).*\"code\"\\s*:\\s*\"([A-Z_]{1,64})\".*", "$1") : "PARTNER_ERROR";
            throw new PartnerException(status.value(), code);
        } catch (RestClientException unreachable) {
            throw new PartnerException(503, "PARTNER_UNAVAILABLE");
        }
    }
}
