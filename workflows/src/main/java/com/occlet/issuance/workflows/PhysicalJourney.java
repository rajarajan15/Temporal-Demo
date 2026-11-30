package com.occlet.issuance.workflows;

import com.occlet.issuance.contracts.CancelOutcome;
import com.occlet.issuance.contracts.CancelRequest;
import com.occlet.issuance.contracts.CardProgress;
import com.occlet.issuance.contracts.CardSuperseded;
import com.occlet.issuance.contracts.PartnerEvent;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewOutcome;
import com.occlet.issuance.contracts.WorkflowTypes;
import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.UpdateMethod;
import io.temporal.workflow.UpdateValidatorMethod;

/**
 * The calls every physical journey takes, so the API, webhooks and UI treat them alike. Not a
 * workflow interface itself: each journey's interface extends it and adds its own workflow method.
 */
public interface PhysicalJourney {
    @QueryMethod(name = WorkflowTypes.PROGRESS_QUERY)
    CardProgress progress();

    /** Bureau, courier and processor events. Fire and forget, so a signal. Duplicates are ignored by event ID. */
    @SignalMethod(name = WorkflowTypes.PARTNER_EVENT_SIGNAL)
    void partnerEvent(PartnerEvent event);

    /** From a recovery case that took over this card (amendment A19). */
    @SignalMethod(name = WorkflowTypes.SUPERSEDED_SIGNAL)
    void cardSuperseded(CardSuperseded notice);

    /** Every decision, from an operator, the customer, or the API after an OTP check. */
    @UpdateMethod(name = WorkflowTypes.REVIEW_UPDATE)
    ReviewOutcome review(ReviewDecision decision);

    @UpdateValidatorMethod(updateName = WorkflowTypes.REVIEW_UPDATE)
    void validateReview(ReviewDecision decision);

    /** Refused from the point of no return, set before the card goes to the bureau (A2, A7). */
    @UpdateMethod(name = WorkflowTypes.CANCEL_UPDATE)
    CancelOutcome cancel(CancelRequest request);

    @UpdateValidatorMethod(updateName = WorkflowTypes.CANCEL_UPDATE)
    void validateCancel(CancelRequest request);
}
