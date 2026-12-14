package com.mycompany.agentesp3.model.grid;

import org.json.JSONObject;

/**
 * Lectura del sensor opcional de energía 'grid.energy'.
 * Soporta mode = "FINITE" (con remaining) o mode = "UNLIMITED".
 */
public final class GridEnergy {

    private final String mode;
    private final int remaining;

    public GridEnergy(String mode, int remaining) {
        this.mode = mode != null ? mode : "UNLIMITED";
        this.remaining = remaining;
    }

    public static GridEnergy unlimited() {
        return new GridEnergy("UNLIMITED", Integer.MAX_VALUE);
    }

    public static GridEnergy fromJson(JSONObject json) {
        if (json == null) {
            return unlimited();
        }
        JSONObject val = json.has("value") ? json.getJSONObject("value") : json;
        String mode = val.optString("mode", "UNLIMITED");
        int remaining = "FINITE".equalsIgnoreCase(mode) ? val.optInt("remaining", 0) : Integer.MAX_VALUE;
        return new GridEnergy(mode, remaining);
    }

    public String getMode() {
        return mode;
    }

    public int getRemaining() {
        return remaining;
    }

    public boolean isFinite() {
        return "FINITE".equalsIgnoreCase(mode);
    }

    /** Indica si aún queda energía disponible ({@code true} siempre si el modo es {@code UNLIMITED}). */
    public boolean hasEnergy() {
        return !isFinite() || remaining > 0;
    }

    @Override
    public String toString() {
        return isFinite() ? String.format("%d (FINITE)", remaining) : "UNLIMITED";
    }
}
