package com.mycompany.agentesp3.model.grid;

/**
 * Acciones físicas de movimiento cardinal en el entorno Grid 2D de DBA Lab.
 * - (0, 0) es la esquina superior izquierda.
 * - X crece hacia el Este (dx=+1), Y crece hacia el Sur (dy=+1).
 */
public enum GridAction {

    MOVE_NORTH("grid.move.north", 0, -1),
    MOVE_EAST("grid.move.east", 1, 0),
    MOVE_SOUTH("grid.move.south", 0, 1),
    MOVE_WEST("grid.move.west", -1, 0);

    private final String actionCode;
    private final int dx;
    private final int dy;

    GridAction(String actionCode, int dx, int dy) {
        this.actionCode = actionCode;
        this.dx = dx;
        this.dy = dy;
    }

    public String getActionCode() {
        return actionCode;
    }

    public int getDx() {
        return dx;
    }

    public int getDy() {
        return dy;
    }

    public GridAction opposite() {
        return switch (this) {
            case MOVE_NORTH -> MOVE_SOUTH;
            case MOVE_SOUTH -> MOVE_NORTH;
            case MOVE_EAST -> MOVE_WEST;
            case MOVE_WEST -> MOVE_EAST;
        };
    }

    public static GridAction fromActionCode(String code) {
        if (code == null) {
            return null;
        }
        for (GridAction action : values()) {
            if (action.actionCode.equalsIgnoreCase(code.trim())) {
                return action;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return actionCode;
    }
}
