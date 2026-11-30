package com.occlet.issuance.contracts;

import java.util.List;

/**
 * A pending decision.
 *
 * @param actor who must decide
 * @param allowedActions the actions accepted now. Can be narrower than the kind's own list
 * @param recommendation what the partner check suggested, for example "POSSIBLE_MATCH"
 * @param rejectReasons reason codes accepted with a rejection
 * @param deadlineMillis when the wait times out, if it does
 */
public record ReviewItem(
        ReviewKind kind,
        String step,
        String reasonCode,
        Long sinceMillis,
        Actor actor,
        List<ReviewAction> allowedActions,
        String recommendation,
        List<String> rejectReasons,
        Long deadlineMillis) {
    public ReviewItem(ReviewKind kind, String step, String reasonCode, Long sinceMillis) {
        this(kind, step, reasonCode, sinceMillis, kind.actor(), kind.actions(), null, List.of(), null);
    }
}
