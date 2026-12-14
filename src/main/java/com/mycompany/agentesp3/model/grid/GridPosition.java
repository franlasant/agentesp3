package com.mycompany.agentesp3.model.grid;

import java.util.Objects;
import org.json.JSONObject;

/**
 * Posición inmutable (x, y) en la cuadrícula del entorno Grid 2D.
 */
public final class GridPosition {

    private final int x;
    private final int y;

    public GridPosition(int x, int y) {
        this.x = x;
        this.y = y;
    }

    public static GridPosition fromJson(JSONObject json) {
        if (json == null) {
            throw new IllegalArgumentException("El JSON de posición no puede ser nulo.");
        }
        JSONObject val = json.has("value") ? json.getJSONObject("value") : json;
        return new GridPosition(val.getInt("x"), val.getInt("y"));
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    /** Devuelve la posición adyacente al aplicar una acción cardinal. */
    public GridPosition neighbor(GridAction action) {
        Objects.requireNonNull(action, "La acción no puede ser nula.");
        return new GridPosition(this.x + action.getDx(), this.y + action.getDy());
    }

    public GridAction actionTowards(GridPosition targetNeighbor) {
        if (targetNeighbor == null) {
            return null;
        }
        int dx = targetNeighbor.x - this.x;
        int dy = targetNeighbor.y - this.y;
        for (GridAction action : GridAction.values()) {
            if (action.getDx() == dx && action.getDy() == dy) {
                return action;
            }
        }
        return null;
    }

    /** Calcula la distancia L1 (Manhattan) hasta {@code other} (usada en desempates y fallback). */
    public int manhattanDistance(GridPosition other) {
        if (other == null) {
            return Integer.MAX_VALUE;
        }
        return Math.abs(this.x - other.x) + Math.abs(this.y - other.y);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        GridPosition that = (GridPosition) o;
        return x == that.x && y == that.y;
    }

    @Override
    public int hashCode() {
        return Objects.hash(x, y);
    }

    @Override
    public String toString() {
        return String.format("(%d, %d)", x, y);
    }
}
