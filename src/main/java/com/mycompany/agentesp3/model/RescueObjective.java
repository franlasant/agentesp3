package com.mycompany.agentesp3.model;

import com.mycompany.agentesp3.model.grid.GridPosition;
import org.json.JSONObject;

/**
 * Representa un objetivo de rescate devuelto por el sensor 'grid.rescue.objective' de Rudolph.
 * Puede ser NONE (antes de activar FIRST), REINDEER (con id, x, y) o CABIN (id, x, y).
 */
public final class RescueObjective {

    public enum Kind {
        NONE,
        REINDEER,
        CABIN;

        public static Kind fromString(String value) {
            if (value == null || value.isBlank()) {
                return NONE;
            }
            try {
                return Kind.valueOf(value.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return NONE;
            }
        }
    }

    private final Kind kind;
    private final int id;
    private final GridPosition position;

    public RescueObjective(Kind kind, int id, GridPosition position) {
        this.kind = kind != null ? kind : Kind.NONE;
        this.id = id;
        this.position = position;
    }

    public static RescueObjective none() {
        return new RescueObjective(Kind.NONE, -1, null);
    }

    public static RescueObjective fromPerceptionJson(JSONObject json) {
        JSONObject val = json.has("value") ? json.getJSONObject("value") : json;
        return fromJson(val);
    }

    public static RescueObjective fromJson(JSONObject val) {
        Kind kind = Kind.fromString(val.optString("kind", "NONE"));
        if (kind == Kind.NONE) {
            return none();
        }
        int id = val.optInt("id", -1);
        GridPosition pos = new GridPosition(val.getInt("x"), val.getInt("y"));
        return new RescueObjective(kind, id, pos);
    }

    /** Serializa el objetivo a JSON plano para enviarlo en el {@code INFORM_REF} de Rudolph al Buscador. */
    public JSONObject toJson() {
        JSONObject obj = new JSONObject();
        obj.put("kind", kind.name());
        if (kind != Kind.NONE) {
            obj.put("id", id);
            if (position != null) {
                obj.put("x", position.getX());
                obj.put("y", position.getY());
            }
        }
        return obj;
    }

    public Kind getKind() {
        return kind;
    }

    public int getId() {
        return id;
    }

    public GridPosition getPosition() {
        return position;
    }

    public boolean isReindeer() {
        return kind == Kind.REINDEER;
    }

    public boolean isCabin() {
        return kind == Kind.CABIN;
    }

    public boolean isNone() {
        return kind == Kind.NONE;
    }

    @Override
    public String toString() {
        if (kind == Kind.NONE) {
            return "NONE";
        }
        return String.format("%s#%d@%s", kind.name(), id, position);
    }
}
