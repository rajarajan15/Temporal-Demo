package com.occlet.issuance.contracts;

import java.util.List;

/** Cards expiring within the renewal lead time, in card ID order. */
public record ExpiringPage(List<CardInfo> cards, String nextCursor) {}
