package com.mycompany.agentesp3.navigation;

/**
 * Tipos de celda dentro del mapa mental del buscador.
 */
public enum CellType {
    UNKNOWN('?'),
    FREE('.'),
    OBSTACLE('#');

    private final char symbol;

    CellType(char symbol) {
        this.symbol = symbol;
    }

    public char getSymbol() {
        return symbol;
    }
}
