package com.occlet.issuance.activities.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Input for one physical journey activity. {@code step} is the progress step name, with an attempt
 * suffix when the step repeats ("submitToBureau-2"). The activity builds its idempotency key as
 * tenant:request:step, so every retry of that attempt sends the same key, and a remake sends a new one.
 * Params carry references and small values only.
 */
public record StepCommand(RequestScope scope, String step, String cardId, Map<String, String> params) {
    public static StepCommand of(RequestScope scope, String step) {
        return new StepCommand(scope, step, null, Map.of());
    }

    public StepCommand card(String id) {
        return new StepCommand(scope, step, id, params);
    }

    public StepCommand with(String key, Object value) {
        if (value == null) {
            return this;
        }
        Map<String, String> next = new LinkedHashMap<>(params);
        next.put(key, String.valueOf(value));
        return new StepCommand(scope, step, cardId, next);
    }

    public String param(String key) {
        return params == null ? null : params.get(key);
    }
}
