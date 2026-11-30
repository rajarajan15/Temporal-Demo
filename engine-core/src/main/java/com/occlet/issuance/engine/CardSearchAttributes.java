package com.occlet.issuance.engine;

import com.occlet.issuance.contracts.CardRequest;
import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.SearchAttributeNames;
import io.temporal.common.SearchAttributeKey;
import io.temporal.common.SearchAttributes;

public final class CardSearchAttributes {
    public static final SearchAttributeKey<String> TENANT_ID = SearchAttributeKey.forKeyword(SearchAttributeNames.TENANT_ID);
    public static final SearchAttributeKey<String> CARD_ID = SearchAttributeKey.forKeyword(SearchAttributeNames.CARD_ID);
    public static final SearchAttributeKey<String> CARD_TYPE = SearchAttributeKey.forKeyword(SearchAttributeNames.CARD_TYPE);
    public static final SearchAttributeKey<String> CARD_STATUS = SearchAttributeKey.forKeyword(SearchAttributeNames.CARD_STATUS);
    public static final SearchAttributeKey<String> REQUEST_ID = SearchAttributeKey.forKeyword(SearchAttributeNames.REQUEST_ID);
    public static final SearchAttributeKey<String> JOURNEY = SearchAttributeKey.forKeyword(SearchAttributeNames.JOURNEY);
    public static final SearchAttributeKey<String> PENDING_ACTOR = SearchAttributeKey.forKeyword(SearchAttributeNames.PENDING_ACTOR);
    public static final SearchAttributeKey<String> CUSTOMER_REF = SearchAttributeKey.forKeyword(SearchAttributeNames.CUSTOMER_REF);

    /** No decision pending. */
    public static final String NOBODY = "NONE";

    private CardSearchAttributes() {}

    public static SearchAttributes initial(CardRequest request) {
        return SearchAttributes.newBuilder()
                .set(TENANT_ID, request.tenantId())
                .set(CARD_TYPE, request.cardType().name())
                .set(CARD_STATUS, CardStatus.REQUESTED.name())
                .set(REQUEST_ID, request.requestId())
                .build();
    }

    /** Start attributes for a physical journey or recovery case. customerRef may be null when the case is bank-detected. */
    public static SearchAttributes journey(String tenantId, String requestId, String journey, String customerRef, String cardId) {
        SearchAttributes.Builder builder = SearchAttributes.newBuilder()
                .set(TENANT_ID, tenantId)
                .set(CARD_TYPE, "PHYSICAL")
                .set(CARD_STATUS, CardStatus.REQUESTED.name())
                .set(REQUEST_ID, requestId)
                .set(JOURNEY, journey)
                .set(PENDING_ACTOR, NOBODY);
        if (customerRef != null) {
            builder.set(CUSTOMER_REF, customerRef);
        }
        if (cardId != null) {
            builder.set(CARD_ID, cardId);
        }
        return builder.build();
    }
}
