package com.mycompany.agentesp3.navigation;

import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridBumpers;
import com.mycompany.agentesp3.model.grid.GridPosition;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Mapa mental espacial persistente del buscador durante toda la misión de rescate
 * (conserva lo explorado al pasar de un reno al siguiente y hacia la cabaña).
 *
 * Incluye contador de obstáculos (obstacleCount) para que PathPlanner solo recalcule
 * la heurística BFS cuando realmente aparece un muro nuevo o cambia el destino.
 */
public class MentalMap {

    // Estado conocido del grid, frecuencia de visitas (anti-bucles) y conjunto de muros
    private final Map<GridPosition, CellType> cells = new HashMap<>();
    private final Map<GridPosition, Integer> visitCounts = new HashMap<>();
    private final Set<GridPosition> obstacles = new HashSet<>();

    // Contador incremental para que PathPlanner detecte nuevos muros en O(1)
    private int obstacleCount = 0;
    private int minX = Integer.MAX_VALUE;
    private int maxX = Integer.MIN_VALUE;
    private int minY = Integer.MAX_VALUE;
    private int maxY = Integer.MIN_VALUE;

    /** Registra la coordenada de un objetivo para incluirla en el rectángulo envolvente del mapa. */
    public void registerTarget(GridPosition target) {
        if (target != null) {
            expandBounds(target);
        }
    }

    /**
     * Marca la celda actual como {@link CellType#FREE}, incrementa su contador de visitas
     * y actualiza las 4 celdas vecinas según los {@link GridBumpers} percibidos (si los hay).
     */
    public void updateFromPerceptions(GridPosition current, GridBumpers bumpers) {
        if (current == null) {
            return;
        }
        setCell(current, CellType.FREE);
        visitCounts.put(current, visitCounts.getOrDefault(current, 0) + 1);

        if (bumpers != null) {
            for (GridAction action : GridAction.values()) {
                GridPosition neighbor = current.neighbor(action);
                if (bumpers.isBlocked(action)) {
                    setCell(neighbor, CellType.OBSTACLE);
                } else {
                    setCell(neighbor, CellType.FREE);
                }
            }
        }
    }

    /** Marca explícitamente una celda como obstáculo (por ejemplo si un bumper rechaza el paso). */
    public void markObstacle(GridPosition pos) {
        if (pos != null) {
            setCell(pos, CellType.OBSTACLE);
        }
    }

    private void setCell(GridPosition pos, CellType type) {
        CellType prev = cells.put(pos, type);
        if (type == CellType.OBSTACLE && prev != CellType.OBSTACLE) {
            obstacles.add(pos);
            obstacleCount++;
        } else if (type != CellType.OBSTACLE && prev == CellType.OBSTACLE) {
            obstacles.remove(pos);
            obstacleCount = obstacles.size();
        }
        expandBounds(pos);
    }

    private void expandBounds(GridPosition pos) {
        if (pos.getX() < minX) minX = pos.getX();
        if (pos.getX() > maxX) maxX = pos.getX();
        if (pos.getY() < minY) minY = pos.getY();
        if (pos.getY() > maxY) maxY = pos.getY();
    }

    public CellType getCellType(GridPosition pos) {
        return cells.getOrDefault(pos, CellType.UNKNOWN);
    }

    /**
     * Suposición optimista (estilo Frechet/D* Lite): una celda se considera transitable
     * mientras no se haya observado como {@link CellType#OBSTACLE} ({@code FREE} o {@code UNKNOWN}).
     */
    public boolean isTransitable(GridPosition pos) {
        return getCellType(pos) != CellType.OBSTACLE;
    }

    /** Devuelve {@code true} solo si la celda ya se ha verificado como libre. */
    public boolean isKnownFree(GridPosition pos) {
        return getCellType(pos) == CellType.FREE;
    }

    /**
     * Identifica celdas frontera: ya confirmadas como libres, aún no pisadas y adyacentes
     * a al menos una celda {@code UNKNOWN} desde la cual ampliar el mapa.
     */
    public boolean isFrontier(GridPosition pos) {
        return isKnownFree(pos) && getVisitCount(pos) == 0 && countUnknownNeighbors(pos) > 0;
    }

    /** Cuenta cuántos de los 4 vecinos cardinales de {@code pos} siguen siendo {@code UNKNOWN}. */
    public int countUnknownNeighbors(GridPosition pos) {
        int count = 0;
        for (GridAction action : GridAction.values()) {
            if (getCellType(pos.neighbor(action)) == CellType.UNKNOWN) {
                count++;
            }
        }
        return count;
    }

    public int getVisitCount(GridPosition pos) {
        return visitCounts.getOrDefault(pos, 0);
    }

    public int getObstacleCount() {
        return obstacleCount;
    }

    public Set<GridPosition> getObstacles() {
        return Collections.unmodifiableSet(obstacles);
    }

    /**
     * Construye una lectura sintética de bumpers a partir del mapa conocido
     * (útil cuando los 4 vecinos de 'pos' ya se conocen y se omite el POST grid.bumpers).
     */
    public GridBumpers buildSyntheticBumpers(GridPosition pos) {
        return new GridBumpers(
                !isKnownFree(pos.neighbor(GridAction.MOVE_NORTH)),
                !isKnownFree(pos.neighbor(GridAction.MOVE_EAST)),
                !isKnownFree(pos.neighbor(GridAction.MOVE_SOUTH)),
                !isKnownFree(pos.neighbor(GridAction.MOVE_WEST))
        );
    }

    public int getMinX() { return minX == Integer.MAX_VALUE ? 0 : minX; }
    public int getMaxX() { return maxX == Integer.MIN_VALUE ? 0 : maxX; }
    public int getMinY() { return minY == Integer.MAX_VALUE ? 0 : minY; }
    public int getMaxY() { return maxY == Integer.MIN_VALUE ? 0 : maxY; }

    public Map<GridPosition, CellType> getKnownCells() {
        return Collections.unmodifiableMap(cells);
    }

    public Map<GridPosition, Integer> getVisitCounts() {
        return Collections.unmodifiableMap(visitCounts);
    }
}
