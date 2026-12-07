package com.mycompany.agentesp3.model;

/**
 * Estados posibles de una ejecución (run) en el servidor DBA Lab.
 */
public enum RunStatus {
    ACTIVE,
    SUCCEEDED,
    FAILED,
    EXPIRED,
    INTERRUPTED,
    UNKNOWN;

    public static RunStatus fromString(String value) {
        if (value == null || value.isBlank()) {
            return UNKNOWN;
        }
        try {
            return RunStatus.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return UNKNOWN;
        }
    }

    public boolean isActive() {
        return this == ACTIVE;
    }

    public boolean isTerminal() {
        return this != ACTIVE;
    }
}
