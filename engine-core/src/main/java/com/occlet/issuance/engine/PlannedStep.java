package com.occlet.issuance.engine;

/**
 * One planned progress entry: the step name used in code and idempotency keys, its specification
 * step ID, its stage, and (inside a journey step such as "P10") the parent it belongs to.
 */
public record PlannedStep(String name, String specId, String stage, String parentSpecId) {
    public static PlannedStep of(String name, String specId, String stage) {
        return new PlannedStep(name, specId, stage, null);
    }

    public PlannedStep under(String parent) {
        return new PlannedStep(name, specId, stage, parent);
    }
}
