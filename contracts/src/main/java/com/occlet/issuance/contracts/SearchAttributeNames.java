package com.occlet.issuance.contracts;

import java.util.List;

/** Every name here must also be in start-temporal.cmd, register-search-attributes.cmd and run-scenarios.ps1 (guard test). */
public final class SearchAttributeNames {
    public static final String TENANT_ID = "TenantId";
    public static final String CARD_ID = "CardId";
    public static final String CARD_TYPE = "CardType";
    public static final String CARD_STATUS = "CardStatus";
    public static final String REQUEST_ID = "RequestId";
    public static final String JOURNEY = "Journey";
    public static final String PENDING_ACTOR = "PendingActor";
    public static final String CUSTOMER_REF = "CustomerRef";
    public static final List<String> ALL = List.of(TENANT_ID, CARD_ID, CARD_TYPE, CARD_STATUS, REQUEST_ID,
            JOURNEY, PENDING_ACTOR, CUSTOMER_REF);

    private SearchAttributeNames() {}
}
