package com.mycompany.agentesp3.navigation;

import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridPosition;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;

/**
 * Planificador de rutas híbrido y escalable para la Práctica 3 (Rescate Multiobjetivo en Grid 2D).
 *
 * Combina lo mejor de la Práctica 2 con escalabilidad para M1 (100x100), M2 (1.000x1.000) y M3 (10.000x10.000):
 * 1. Persistencia de plan (currentPlan): reutiliza la ruta por celdas FREE conocidas en O(1).
 * 2. Heurística híbrida admisible y consistente:
 *    - En mapas/rectángulos de hasta BFS_MAX_BOUNDING_AREA celdas (ej. M1 100x100), usa distancia BFS
 *      desde el objetivo rodeando muros conocidos (evita embudos y barreras en U/triangulares),
 *      CACHEADA por (objetivo, obstacleCount, límites) para no recalcular en campo abierto.
 *    - En mapas masivos (M2 1.000x1.000, M3 10.000x10.000), cambia automáticamente a distancia
 *      Manhattan O(1) en tiempo y memoria para evitar OutOfMemoryError.
 * 3. Avance directo O(1) hacia una frontera que reduce h(n) en 1 (equivalente exacto a A*).
 * 4. A* sobre el mapa conocido (solo celdas FREE) hacia el objetivo o la mejor frontera alcanzable.
 */
public class PathPlanner {

    private static final int UNREACHABLE = Integer.MAX_VALUE / 4;

    /** Límite de área del rectángulo para ejecutar BFS (160.000 celdas ~= 400x400). */
    private static final long BFS_MAX_BOUNDING_AREA = 160_000L;

    private final Queue<GridAction> currentPlan = new ArrayDeque<>();
    private GridPosition expectedPosition = null;
    private GridPosition activeTarget = null;

    private int replanCount = 0;
    private int totalExpandedNodes = 0;
    private int bfsComputations = 0;

    // Caché de distancias BFS
    private final Map<GridPosition, Integer> distanceToTarget = new HashMap<>();
    private boolean bfsActive = false;
    private GridPosition cachedBfsTarget = null;
    private int cachedObstacleCount = -1;
    private int cachedMinX, cachedMaxX, cachedMinY, cachedMaxY;

    private static final class SearchNode implements Comparable<SearchNode> {
        final GridPosition position;
        final SearchNode parent;
        final GridAction actionFromParent;
        final int g;
        final int h;
        final int f;
        final int visits;
        final int unknownNeighbors;
        final long sequenceOrder;

        SearchNode(GridPosition position, SearchNode parent, GridAction actionFromParent,
                   int g, int h, int visits, int unknownNeighbors, long sequenceOrder) {
            this.position = position;
            this.parent = parent;
            this.actionFromParent = actionFromParent;
            this.g = g;
            this.h = h;
            this.f = g + h;
            this.visits = visits;
            this.unknownNeighbors = unknownNeighbors;
            this.sequenceOrder = sequenceOrder;
        }

        @Override
        public int compareTo(SearchNode other) {
            int cmp = Integer.compare(this.f, other.f);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(this.g, other.g);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(this.visits, other.visits);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(other.unknownNeighbors, this.unknownNeighbors);
            if (cmp != 0) return cmp;
            return Long.compare(this.sequenceOrder, other.sequenceOrder);
        }
    }

    /**
     * Decide la siguiente acción cardinal para avanzar hacia 'target' usando el mapa mental persistente.
     */
    public Optional<GridAction> findNextAction(GridPosition start, GridPosition target, MentalMap mentalMap) {
        if (start == null || target == null || mentalMap == null || start.equals(target)) {
            currentPlan.clear();
            expectedPosition = null;
            return Optional.empty();
        }

        // Si cambió el objetivo (nuevo reno o cabaña), invalidar la cola de pasos anterior
        if (!target.equals(activeTarget)) {
            currentPlan.clear();
            expectedPosition = null;
            activeTarget = target;
            mentalMap.registerTarget(target);
        }

        // 1. Reutilizar el plan en cola si seguimos en la posición esperada y el siguiente paso es FREE
        if (!currentPlan.isEmpty() && start.equals(expectedPosition)) {
            GridAction nextAction = currentPlan.peek();
            GridPosition nextPos = start.neighbor(nextAction);
            if (mentalMap.isKnownFree(nextPos)) {
                currentPlan.poll();
                expectedPosition = nextPos;
                return Optional.of(nextAction);
            }
            currentPlan.clear();
        } else {
            currentPlan.clear();
        }

        // Preparar/actualizar la heurística (BFS cacheado si cabe en memoria, Manhattan si es mapa masivo)
        ensureHeuristicReady(target, mentalMap);

        // 2. Avance directo O(1) hacia el objetivo adyacente o una frontera que reduce h en 1
        GridAction directAction = findDirectForwardFrontier(start, target, mentalMap);
        if (directAction != null) {
            expectedPosition = start.neighbor(directAction);
            return Optional.of(directAction);
        }

        // 3. Planificar con A* sobre el grafo conocido (solo celdas FREE)
        List<GridAction> newPlan = mentalMap.isTransitable(target)
                ? searchKnownMap(start, target, mentalMap)
                : Collections.emptyList();
        if (newPlan.isEmpty()) {
            expectedPosition = null;
            return Optional.empty();
        }

        currentPlan.addAll(newPlan);
        GridAction firstAction = currentPlan.poll();
        expectedPosition = start.neighbor(firstAction);
        return Optional.of(firstAction);
    }

    public List<GridAction> findPath(GridPosition start, GridPosition target, MentalMap mentalMap) {
        if (start == null || target == null || mentalMap == null || start.equals(target)) {
            return Collections.emptyList();
        }
        if (!mentalMap.isTransitable(target)) {
            return Collections.emptyList();
        }
        ensureHeuristicReady(target, mentalMap);
        return searchKnownMap(start, target, mentalMap);
    }

    private List<GridAction> searchKnownMap(GridPosition start, GridPosition target, MentalMap mentalMap) {
        replanCount++;

        PriorityQueue<SearchNode> openSet = new PriorityQueue<>();
        Set<GridPosition> closedSet = new HashSet<>();
        Map<GridPosition, Integer> bestG = new HashMap<>();

        long seqCounter = 0;
        SearchNode root = new SearchNode(
                start, null, null, 0, h(start, target),
                mentalMap.getVisitCount(start),
                mentalMap.countUnknownNeighbors(start),
                seqCounter++
        );
        openSet.add(root);
        bestG.put(start, 0);

        while (!openSet.isEmpty()) {
            SearchNode current = openSet.poll();

            if (!current.position.equals(start)
                    && (current.position.equals(target)
                        || (mentalMap.isFrontier(current.position) && current.h < UNREACHABLE))) {
                return reconstructActions(current);
            }

            if (!closedSet.add(current.position)) {
                continue;
            }
            totalExpandedNodes++;

            for (GridAction action : GridAction.values()) {
                GridPosition neighborPos = current.position.neighbor(action);
                if (closedSet.contains(neighborPos) || !mentalMap.isKnownFree(neighborPos)) {
                    continue;
                }

                int tentativeG = current.g + 1;
                Integer previousBestG = bestG.get(neighborPos);
                if (previousBestG == null || tentativeG < previousBestG) {
                    bestG.put(neighborPos, tentativeG);
                    int heuristic = h(neighborPos, target);
                    SearchNode neighborNode = new SearchNode(
                            neighborPos, current, action, tentativeG, heuristic,
                            mentalMap.getVisitCount(neighborPos),
                            mentalMap.countUnknownNeighbors(neighborPos),
                            seqCounter++
                    );
                    openSet.add(neighborNode);
                }
            }
        }
        return Collections.emptyList();
    }

    private GridAction findDirectForwardFrontier(GridPosition start, GridPosition target, MentalMap mentalMap) {
        if (!mentalMap.isTransitable(target)) {
            return null;
        }
        int currentH = h(start, target);
        GridAction bestAction = null;
        int bestUnknownNeighbors = -1;

        for (GridAction action : GridAction.values()) {
            GridPosition neighbor = start.neighbor(action);
            if (!mentalMap.isKnownFree(neighbor)) {
                continue;
            }
            if (neighbor.equals(target)) {
                return action;
            }
            if (h(neighbor, target) < currentH && mentalMap.isFrontier(neighbor)) {
                int unknown = mentalMap.countUnknownNeighbors(neighbor);
                if (unknown > bestUnknownNeighbors) {
                    bestUnknownNeighbors = unknown;
                    bestAction = action;
                }
            }
        }
        return bestAction;
    }

    /**
     * Calcula o reutiliza la heurística BFS si el rectángulo es manejable; en mapas masivos
     * (M2 1.000x1.000 / M3 10.000x10.000) activa el modo Manhattan O(1).
     */
    private void ensureHeuristicReady(GridPosition target, MentalMap mentalMap) {
        int minX = Math.min(mentalMap.getMinX(), target.getX()) - 1;
        int maxX = Math.max(mentalMap.getMaxX(), target.getX()) + 1;
        int minY = Math.min(mentalMap.getMinY(), target.getY()) - 1;
        int maxY = Math.max(mentalMap.getMaxY(), target.getY()) + 1;

        long width = (long) maxX - minX + 1L;
        long height = (long) maxY - minY + 1L;
        long area = (width > 0 && height > 0 && width <= BFS_MAX_BOUNDING_AREA)
                ? width * height
                : Long.MAX_VALUE;

        if (area > BFS_MAX_BOUNDING_AREA) {
            // Mapa masivo (M2/M3): usar Manhattan O(1) para garantizar escalabilidad sin OOM
            if (bfsActive) {
                distanceToTarget.clear();
                bfsActive = false;
            }
            return;
        }

        // Si ya tenemos el BFS calculado para este mismo target, sin muros nuevos y dentro de los límites, reutilizar
        int obsCount = mentalMap.getObstacleCount();
        if (bfsActive
                && target.equals(cachedBfsTarget)
                && obsCount == cachedObstacleCount
                && minX >= cachedMinX && maxX <= cachedMaxX
                && minY >= cachedMinY && maxY <= cachedMaxY) {
            return;
        }

        computeDistances(target, mentalMap, minX, maxX, minY, maxY);
        bfsActive = true;
        cachedBfsTarget = target;
        cachedObstacleCount = obsCount;
        cachedMinX = minX;
        cachedMaxX = maxX;
        cachedMinY = minY;
        cachedMaxY = maxY;
    }

    private void computeDistances(GridPosition target, MentalMap mentalMap,
                                  int minX, int maxX, int minY, int maxY) {
        bfsComputations++;
        distanceToTarget.clear();

        Queue<GridPosition> queue = new ArrayDeque<>();
        distanceToTarget.put(target, 0);
        queue.add(target);

        while (!queue.isEmpty()) {
            GridPosition current = queue.poll();
            int next = distanceToTarget.get(current) + 1;
            for (GridAction action : GridAction.values()) {
                GridPosition neighbor = current.neighbor(action);
                if (neighbor.getX() < minX || neighbor.getX() > maxX
                        || neighbor.getY() < minY || neighbor.getY() > maxY) {
                    continue;
                }
                if (distanceToTarget.containsKey(neighbor) || !mentalMap.isTransitable(neighbor)) {
                    continue;
                }
                distanceToTarget.put(neighbor, next);
                queue.add(neighbor);
            }
        }
    }

    private int h(GridPosition position, GridPosition target) {
        if (!bfsActive) {
            return position.manhattanDistance(target);
        }
        return distanceToTarget.getOrDefault(position, UNREACHABLE);
    }

    public void clearPlan() {
        currentPlan.clear();
        expectedPosition = null;
        cachedObstacleCount = -1;
    }

    public List<GridAction> getRemainingPlan() {
        return Collections.unmodifiableList(new ArrayList<>(currentPlan));
    }

    public int getReplanCount() { return replanCount; }
    public int getTotalExpandedNodes() { return totalExpandedNodes; }
    public int getBfsComputations() { return bfsComputations; }
    public boolean isBfsHeuristicActive() { return bfsActive; }

    private List<GridAction> reconstructActions(SearchNode goalNode) {
        List<GridAction> actions = new ArrayList<>();
        SearchNode cursor = goalNode;
        while (cursor.parent != null) {
            actions.add(cursor.actionFromParent);
            cursor = cursor.parent;
        }
        Collections.reverse(actions);
        return actions;
    }
}
