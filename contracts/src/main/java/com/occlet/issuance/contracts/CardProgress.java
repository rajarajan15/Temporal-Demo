package com.occlet.issuance.contracts;

import java.util.List;
import java.util.Map;

/**
 * What the progress query returns.
 *
 * @param status the card status
 * @param pendingReview the decision someone must make, or null
 * @param finished true once the workflow has reached its final state
 * @param requestStatus the request's own status (physical journeys), or null
 * @param journey which journey this is (physical journeys), or null
 * @param facts small, safe references and values, such as the new card ID or a tracking reference
 */
public record CardProgress(
        CardStatus status,
        String reasonCode,
        CardRef card,
        List<StepRecord> steps,
        ReviewItem pendingReview,
        Boolean finished,
        RequestStatus requestStatus,
        Journey journey,
        Map<String, String> facts) {
    public CardProgress(CardStatus status, String reasonCode, CardRef card, List<StepRecord> steps,
            ReviewItem pendingReview, Boolean finished) {
        this(status, reasonCode, card, steps, pendingReview, finished, null, null, null);
    }
}
