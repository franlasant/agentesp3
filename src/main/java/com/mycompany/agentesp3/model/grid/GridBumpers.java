package com.mycompany.agentesp3.model.grid;

import org.json.JSONObject;

/**
 * Lectura del sensor de proximidad 'grid.bumpers' (true = bloqueado por muro o límite).
 */
public final class GridBumpers {

    private final boolean north;
    private final boolean east;
    private final boolean south;
    private final boolean west;

    public GridBumpers(boolean north, boolean east, boolean south, boolean west) {
        this.north = north;
        this.east = east;
        this.south = south;
        this.west = west;
    }

    public static GridBumpers fromJson(JSONObject json) {
        if (json == null) {
            throw new IllegalArgumentException("El JSON de bumpers no puede ser nulo.");
        }
        JSONObject val = json.has("value") ? json.getJSONObject("value") : json;
        return new GridBumpers(
                val.getBoolean("north"),
                val.getBoolean("east"),
                val.getBoolean("south"),
                val.getBoolean("west")
        );
    }

    public boolean isBlocked(GridAction action) {
        if (action == null) {
            return true;
        }
        return switch (action) {
            case MOVE_NORTH -> north;
            case MOVE_EAST -> east;
            case MOVE_SOUTH -> south;
            case MOVE_WEST -> west;
        };
    }

    /** Devuelve {@code true} si el movimiento {@code action} está libre de muro en ese flanco. */
    public boolean isSafe(GridAction action) {
        return !isBlocked(action);
    }

    public boolean isNorthBlocked() { return north; }
    public boolean isEastBlocked() { return east; }
    public boolean isSouthBlocked() { return south; }
    public boolean isWestBlocked() { return west; }

    @Override
    public String toString() {
        return String.format("[N:%s, E:%s, S:%s, W:%s]",
                north ? "MURO" : "libre",
                east ? "MURO" : "libre",
                south ? "MURO" : "libre",
                west ? "MURO" : "libre");
    }
}
