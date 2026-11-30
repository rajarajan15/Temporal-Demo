package com.occlet.issuance.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.protobuf.ByteString;
import com.occlet.issuance.contracts.Actor;
import com.occlet.issuance.contracts.CardChangeRequest;
import com.occlet.issuance.contracts.JourneyPolicy;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.engine.PlatformDataConverter;
import io.temporal.api.common.v1.Payload;
import org.junit.jupiter.api.Test;

/**
 * Messages only ever gain optional fields (plan 3.3). An older message, with fields missing, and a newer
 * one, with fields this build does not know, must both still be read.
 */
class MessageCompatibilityTest {
    private static <T> T read(String json, Class<T> type) {
        Payload payload = Payload.newBuilder()
                .putMetadata("encoding", ByteString.copyFromUtf8("json/plain"))
                .setData(ByteString.copyFromUtf8(json))
                .build();
        return PlatformDataConverter.create().fromPayload(payload, type, type);
    }

    @Test
    void aDecisionFromBeforePhysicalCardsIsAnOperatorDecision() {
        ReviewDecision decision = read("{\"action\":\"APPROVE\",\"reviewer\":\"ops-1\"}", ReviewDecision.class);
        assertEquals(ReviewAction.APPROVE, decision.action());
        assertEquals(Actor.OPERATOR, decision.effectiveRole());
        assertNull(decision.reasonCode());
    }

    @Test
    void aFieldFromANewerBuildIsIgnored() {
        CardChangeRequest change = read("{\"requestId\":\"r\",\"tenantId\":\"bank-a\",\"fromTheFuture\":{\"x\":1}}", CardChangeRequest.class);
        assertEquals("r", change.requestId());
        assertNull(change.policy());
    }

    @Test
    void aPolicyWithMissingFieldsTakesTheDefaults() {
        JourneyPolicy policy = read("{\"maxRemakes\":5}", JourneyPolicy.class).resolved();
        assertEquals(5, policy.maxRemakes());
        assertEquals(JourneyPolicy.defaults().activationWindowSeconds(), policy.activationWindowSeconds());
    }
}
