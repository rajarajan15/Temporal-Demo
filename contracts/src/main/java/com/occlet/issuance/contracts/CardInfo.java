package com.occlet.issuance.contracts;

/**
 * The current state of a card, owned for now by the processor (amendment A17). References only: the
 * card number stays inside the processor.
 *
 * @param originRequestId the request whose journey created this card
 * @param pinState NONE, PENDING, SET or BLOCKED
 * @param used true once the card has been used
 */
public record CardInfo(
        String cardId,
        String status,
        String fundingType,
        String productCode,
        String customerRef,
        String accountRef,
        String originRequestId,
        Long expiresAtMillis,
        String pinState,
        String replacedBy,
        String replaces,
        Boolean used,
        String controls,
        Integer sequence) {}
