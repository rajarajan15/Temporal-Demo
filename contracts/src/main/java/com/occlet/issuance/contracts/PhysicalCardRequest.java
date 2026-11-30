package com.occlet.issuance.contracts;

import java.util.List;

/**
 * A new physical card request. Steps 1 to 8 happen in the wizard, so this carries their results.
 * Everything is a reference: no name, address or card data.
 *
 * @param channel APP, NET_BANKING, BRANCH, PHONE or STAFF
 * @param raisedBy the staff member for a staff-assisted request, or null
 * @param deliveryMethod COURIER, POST or BRANCH
 * @param incomeBand credit only: HIGH, MEDIUM, LOW or NONE
 * @param consentAtMillis when the API received the explicit consent (spec step 6)
 */
public record PhysicalCardRequest(
        String requestId,
        String tenantId,
        CardType cardType,
        FundingType fundingType,
        String productCode,
        String customerRef,
        String accountRef,
        String channel,
        String raisedBy,
        String nameRef,
        String addressRef,
        String deliveryMethod,
        String incomeBand,
        Long requestedLimitMinor,
        String disclosureVersion,
        String consentVersion,
        Long consentAtMillis,
        List<String> documentRefs,
        DecisionMode decisionMode,
        Integer demoPaceSeconds,
        JourneyPolicy policy) {}
