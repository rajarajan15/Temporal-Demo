package com.occlet.issuance.contracts;

/** Sent by a recovery case to a journey still running for the same card (amendment A19). */
public record CardSuperseded(String caseId, String reason) {}
