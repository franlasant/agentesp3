package com.mycompany.agentesp3.navigation;

import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridPosition;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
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
 * Planificador de rutas jerárquico y escalable para la Práctica 3 (Rescate Multiobjetivo en Grid 2D).
 *
 * Combina dos niveles según la escala del mapa:
 * 1. Mapas manejables (rectángulo global <= 160.000 celdas, ej. M1 100x100):
 *    - BFS exacto 1x1 inverso sobre array primitivo int[] (sin GC) + A* sobre celdas FREE conocidas.
 * 2. Mapas masivos (M2 1.000x1.000 y M3 10.000x10.000):
 *    - Planificación jerárquica en 2 niveles (Coarse-Edge Global BFS + Fine Local BFS):
 *      * Nivel global: rejilla gruesa persistente de macro-celdas (S=5 en M2 -> 250x250; S=25 en M3 -> 420x420)
 *        que cubre el mapa entero (~700 KB, ~1-2 ms por BFS). Nunca olvida muros lejanos y balancea
 *        globalmente todas las ramas del laberinto (evitando tanto el yo-yo de ventanas como los rodeos ciegos de Bug2).
 *      * Nivel local: BFS fino exacto dentro de la macro-celda actual (25x25 = 625 celdas) hacia la frontera
 *        de la siguiente macro-celda óptima (o en vecindario 3x3 si el destino ya está cerca). Si los muros
 *        sellan completamente el paso a una macro-celda vecina, se bloquea esa arista dirigida en el grafo
 *        global y se recalcula el BFS global al instante.
 */
public class PathPlanner {

    public enum HeuristicMode {
        BFS_EXACT("BFS"),
        COARSE_BFS("BFS-Coarse"),
        MANHATTAN("Manhattan");

        private final String label;

        HeuristicMode(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    private static final int UNREACHABLE = Integer.MAX_VALUE / 4;

    /** Límite de área del rectángulo global para ejecutar BFS exacto 1x1 (160.000 celdas ~= 400x400). */
    private static final long BFS_MAX_BOUNDING_AREA = 160_000L;

    private static final GridAction[] CARDINALS = {
        GridAction.MOVE_NORTH,
        GridAction.MOVE_EAST,
        GridAction.MOVE_SOUTH,
        GridAction.MOVE_WEST
    };
    private static final int[] DX = {0, 1, 0, -1};
    private static final int[] DY = {-1, 0, 1, 0};

    private final Queue<GridAction> currentPlan = new ArrayDeque<>();
    private GridPosition expectedPosition = null;
    private GridPosition activeTarget = null;

    private int replanCount = 0;
    private int totalExpandedNodes = 0;
    private int bfsComputations = 0;

    // Estado del BFS exacto 1x1 (M1 y mapas pequeños)
    private HeuristicMode heuristicMode = HeuristicMode.MANHATTAN;
    private GridPosition cachedTarget = null;
    private int cachedObstacleCount = -1;
    private int winMinX, winMaxX, winMinY, winMaxY;
    private int winW = 0, winH = 0;
    private int[] winDist = new int[0];
    private boolean[] winBlocked = new boolean[0];
    private int[] exactBfsQueue = new int[0];

    // Estado del grafo grueso global (M2 / M3)
    private int coarseStep = 0;
    private int coarseDim = 0;
    private byte[] coarseBlockedEdges = new byte[0];
    private int[] coarseDist = new int[0];
    private int[] coarseQueue = new int[0];
    private int cachedCoarseTargetIdx = -1;
    private boolean coarseDistDirty = true;

    // Buffers reutilizables para el BFS fino local (25x25 o 75x75)
    private int[] localDist = new int[0];
    private boolean[] localBlocked = new boolean[0];
    private int[] localQueue = new int[0];

    /**
     * Nodo de búsqueda A* con ordenación determinista multi-criterio:
     * <ol>
     *   <li>Menor coste total {@code f = g + h} (prioriza la heurística BFS).</li>
     *   <li>Menor {@code g} (desempata hacia el camino ya recorrido más corto).</li>
     *   <li>Menor {@code visits} (evita oscilar o repetir celdas ya pisadas).</li>
     *   <li>Mayor {@code unknownNeighbors} (prefiere fronteras sin explorar).</li>
     *   <li>Orden FIFO {@code sequenceOrder} para garantizar determinismo.</li>
     * </ol>
     */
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
     * Decide la siguiente acción cardinal para avanzar hacia {@code target} usando el mapa mental persistente:
     * <ul>
     *   <li>En mapas masivos (área envolvente &gt; 160.000 celdas, ej. M2 y M3), delega en la
     *       planificación jerárquica {@code COARSE_BFS} de 2 niveles.</li>
     *   <li>En mapas manejables (ej. M1 100×100), reutiliza el plan A* cacheado si el agente está en
     *       {@code expectedPosition}, o replanifica con heurística {@code BFS_EXACT} sobre {@code int[]}.</li>
     * </ul>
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
            coarseDistDirty = true;
            mentalMap.registerTarget(target);
        }

        // En mapas masivos (M2 / M3), usar planificación jerárquica Coarse-Edge Global BFS + Local Fine BFS
        if (isMassiveMap(start, target, mentalMap)) {
            currentPlan.clear();
            expectedPosition = null;
            return findNextActionHierarchical(start, target, mentalMap);
        }

        // Mapa manejable (M1 y escenarios <= 400x400): BFS exacto 1x1 + A* con persistencia de plan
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

        ensureExactBfsReady(start, target, mentalMap);

        GridAction directAction = findDirectForwardFrontier(start, target, mentalMap);
        if (directAction != null) {
            expectedPosition = start.neighbor(directAction);
            return Optional.of(directAction);
        }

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
        if (isMassiveMap(start, target, mentalMap)) {
            heuristicMode = HeuristicMode.MANHATTAN;
        } else {
            ensureExactBfsReady(start, target, mentalMap);
        }
        return searchKnownMap(start, target, mentalMap);
    }

    // =========================================================================
    // PLANIFICACIÓN JERÁRQUICA PARA MAPAS MASIVOS (M2 1.000x1.000 / M3 10.000x10.000)
    // =========================================================================

    /**
     * Planificador jerárquico de 2 niveles para mapas masivos (M2/M3):
     * <ol>
     *   <li>Si estamos junto al objetivo, entra directo.</li>
     *   <li>Si estamos en el vecindario 3×3 de macro-celdas del objetivo, ejecuta un BFS fino local exacto.</li>
     *   <li>En el resto de casos, consulta el BFS global sobre macro-celdas ({@code coarseDist}), elige el
     *       mejor macro-vecino con arista abierta y resuelve un BFS fino S×S hasta esa frontera.</li>
     *   <li>Si los muros sellan la frontera elegida, activa el bit correspondiente en {@code coarseBlockedEdges}
     *       y recalcula el BFS global en ~1-2 ms.</li>
     * </ol>
     */
    private Optional<GridAction> findNextActionHierarchical(GridPosition start, GridPosition target, MentalMap mentalMap) {
        if (!mentalMap.isTransitable(target)) {
            return Optional.empty();
        }

        // 0. Si el objetivo es adyacente y libre, entrar directamente
        for (GridAction action : CARDINALS) {
            if (start.neighbor(action).equals(target) && mentalMap.isKnownFree(target)) {
                heuristicMode = HeuristicMode.COARSE_BFS;
                return Optional.of(action);
            }
        }

        ensureCoarseGridInitialized(start, target, mentalMap);
        heuristicMode = HeuristicMode.COARSE_BFS;

        int sx = start.getX();
        int sy = start.getY();
        int tx = target.getX();
        int ty = target.getY();

        int scx = clampCoarse(sx / coarseStep);
        int scy = clampCoarse(sy / coarseStep);
        int tcx = clampCoarse(tx / coarseStep);
        int tcy = clampCoarse(ty / coarseStep);

        // 1. Si el objetivo está en el vecindario 3x3 de macro-celdas, intentar BFS fino exacto directo al objetivo
        if (Math.abs(scx - tcx) <= 1 && Math.abs(scy - tcy) <= 1) {
            int boxMinX = Math.max(0, (Math.min(scx, tcx) - 1) * coarseStep);
            int boxMaxX = (Math.max(scx, tcx) + 2) * coarseStep - 1;
            int boxMinY = Math.max(0, (Math.min(scy, tcy) - 1) * coarseStep);
            int boxMaxY = (Math.max(scy, tcy) + 2) * coarseStep - 1;

            GridAction nearAction = stepByLocalFineBfsToPoint(start, target, mentalMap, boxMinX, boxMaxX, boxMinY, boxMaxY);
            if (nearAction != null) {
                return Optional.of(nearAction);
            }
        }

        // 2. Asegurar BFS global sobre el grafo grueso (cacheado salvo cambio de objetivo o nueva arista bloqueada)
        int targetCoarseIdx = tcy * coarseDim + tcx;
        if (coarseDistDirty || cachedCoarseTargetIdx != targetCoarseIdx) {
            computeCoarseBfs(tcx, tcy);
        }

        int startCoarseIdx = scy * coarseDim + scx;

        // 3. Intentar cruzar hacia la mejor macro-celda vecina; si está sellada, bloquear arista y recalcular
        boolean relaxedOnce = false;
        for (int attempt = 0; attempt < 8; attempt++) {
            if (coarseDist[startCoarseIdx] >= UNREACHABLE) {
                if (!relaxedOnce) {
                    // Por si una macro-celda partida en diagonal bloqueó el paso al entrar por el otro lado
                    relaxedOnce = true;
                    coarseBlockedEdges[startCoarseIdx] = 0;
                    coarseBlockedEdges[targetCoarseIdx] = 0;
                    computeCoarseBfs(tcx, tcy);
                    if (coarseDist[startCoarseIdx] < UNREACHABLE) {
                        continue;
                    }
                }
                // Fallback final: A* sobre el mapa conocido
                List<GridAction> fallback = searchKnownMap(start, target, mentalMap);
                return fallback.isEmpty() ? Optional.empty() : Optional.of(fallback.get(0));
            }

            // Elegir la dirección cardinal no bloqueada con menor coarseDist[vecino]
            int bestDir = -1;
            int bestDist = Integer.MAX_VALUE;
            int bestTieDist = Integer.MAX_VALUE;

            for (int d = 0; d < 4; d++) {
                if ((coarseBlockedEdges[startCoarseIdx] & (1 << d)) != 0) {
                    continue;
                }
                int ncx = scx + DX[d];
                int ncy = scy + DY[d];
                if (ncx < 0 || ncx >= coarseDim || ncy < 0 || ncy >= coarseDim) {
                    continue;
                }
                int nIdx = ncy * coarseDim + ncx;
                int nd = coarseDist[nIdx];
                if (nd >= UNREACHABLE) {
                    continue;
                }
                int centerX = ncx * coarseStep + (coarseStep / 2);
                int centerY = ncy * coarseStep + (coarseStep / 2);
                int tieDist = Math.abs(centerX - tx) + Math.abs(centerY - ty);

                if (nd < bestDist || (nd == bestDist && tieDist < bestTieDist)) {
                    bestDist = nd;
                    bestTieDist = tieDist;
                    bestDir = d;
                }
            }

            if (bestDir < 0) {
                if (!relaxedOnce) {
                    relaxedOnce = true;
                    coarseBlockedEdges[startCoarseIdx] = 0;
                    computeCoarseBfs(tcx, tcy);
                    continue;
                }
                break;
            }

            // Ejecutar BFS fino local dentro de la macro-celda actual (S x S) hacia el borde compartido con el vecino
            GridAction step = stepWithinCoarseCellTowardNeighbor(start, target, mentalMap, scx, scy, bestDir);
            if (step != null) {
                return Optional.of(step);
            }

            // Los muros conocidos dentro de la macro-celda o en la frontera sellan por completo el paso hacia bestDir:
            // bloquear permanentemente esta arista dirigida en el grafo global y recalcular BFS global (~1-2 ms).
            coarseBlockedEdges[startCoarseIdx] |= (byte) (1 << bestDir);
            computeCoarseBfs(tcx, tcy);
        }

        // Último recurso si todo está cerrado
        List<GridAction> fallback = searchKnownMap(start, target, mentalMap);
        return fallback.isEmpty() ? Optional.empty() : Optional.of(fallback.get(0));
    }

    /**
     * Inicializa la rejilla gruesa persistente adaptada a la escala del mapa:
     * M2 (&le;1.200) usa bloques 5×5 (rejilla 250×250) y M3 (&le;10.499) usa bloques 25×25 (rejilla 420×420).
     */
    private void ensureCoarseGridInitialized(GridPosition start, GridPosition target, MentalMap mentalMap) {
        int maxCoord = Math.max(
                Math.max(Math.max(start.getX(), start.getY()), Math.max(target.getX(), target.getY())),
                Math.max(mentalMap.getMaxX(), mentalMap.getMaxY())
        );
        maxCoord = Math.max(maxCoord, 1000);

        if (coarseStep > 0 && maxCoord < (coarseDim * coarseStep)) {
            return;
        }

        // Escala M2 (<= 1.200): S=5 -> 250x250. Escala M3 (<= 10.499): S=25 -> 420x420. Mayor: dinámico.
        if (maxCoord <= 1200) {
            coarseStep = 5;
            coarseDim = 250;
        } else if (maxCoord <= 10499) {
            coarseStep = 25;
            coarseDim = 420;
        } else {
            coarseStep = (maxCoord / 400) + 1;
            coarseDim = (maxCoord / coarseStep) + 10;
        }

        int total = coarseDim * coarseDim;
        coarseBlockedEdges = new byte[total];
        coarseDist = new int[total];
        coarseQueue = new int[total];
        cachedCoarseTargetIdx = -1;
        coarseDistDirty = true;
    }

    private int clampCoarse(int c) {
        if (c < 0) return 0;
        if (c >= coarseDim) return coarseDim - 1;
        return c;
    }

    /**
     * BFS inverso global sobre todo el mapa en resolución gruesa (ej. 420x420 para M3 10.000x10.000).
     * Respeta aristas dirigidas bloqueadas: para llegar desde 'from' hacia 'to' en dirección 'd',
     * verifica que (coarseBlockedEdges[from] & (1 << d)) == 0.
     */
    private void computeCoarseBfs(int tcx, int tcy) {
        bfsComputations++;
        int total = coarseDim * coarseDim;
        Arrays.fill(coarseDist, UNREACHABLE);

        int tIdx = tcy * coarseDim + tcx;
        coarseDist[tIdx] = 0;

        int head = 0;
        int tail = 0;
        coarseQueue[tail++] = tIdx;

        while (head < tail) {
            int curIdx = coarseQueue[head++];
            int curDist = coarseDist[curIdx];
            int cx = curIdx % coarseDim;
            int cy = curIdx / coarseDim;
            int nextDist = curDist + 1;

            // Vecino que entra a curIdx yendo al SUR (d=2): está al NORTE (cy - 1)
            if (cy > 0) {
                int fromIdx = curIdx - coarseDim;
                if (coarseDist[fromIdx] == UNREACHABLE && (coarseBlockedEdges[fromIdx] & (1 << 2)) == 0) {
                    coarseDist[fromIdx] = nextDist;
                    coarseQueue[tail++] = fromIdx;
                }
            }
            // Vecino que entra a curIdx yendo al NORTE (d=0): está al SUR (cy + 1)
            if (cy + 1 < coarseDim) {
                int fromIdx = curIdx + coarseDim;
                if (coarseDist[fromIdx] == UNREACHABLE && (coarseBlockedEdges[fromIdx] & (1 << 0)) == 0) {
                    coarseDist[fromIdx] = nextDist;
                    coarseQueue[tail++] = fromIdx;
                }
            }
            // Vecino que entra a curIdx yendo al ESTE (d=1): está al OESTE (cx - 1)
            if (cx > 0) {
                int fromIdx = curIdx - 1;
                if (coarseDist[fromIdx] == UNREACHABLE && (coarseBlockedEdges[fromIdx] & (1 << 1)) == 0) {
                    coarseDist[fromIdx] = nextDist;
                    coarseQueue[tail++] = fromIdx;
                }
            }
            // Vecino que entra a curIdx yendo al OESTE (d=3): está al ESTE (cx + 1)
            if (cx + 1 < coarseDim) {
                int fromIdx = curIdx + 1;
                if (coarseDist[fromIdx] == UNREACHABLE && (coarseBlockedEdges[fromIdx] & (1 << 3)) == 0) {
                    coarseDist[fromIdx] = nextDist;
                    coarseQueue[tail++] = fromIdx;
                }
            }
        }

        cachedCoarseTargetIdx = tIdx;
        coarseDistDirty = false;
    }

    /**
     * BFS fino exacto dentro de la macro-celda (scx, scy) de tamaño S x S (ej. 25x25 = 625 celdas)
     * desde las celdas de salida transitables hacia la macro-celda vecina en dirección 'dir'.
     * Devuelve la siguiente acción segura hacia el vecino, o null si el paso está completamente sellado.
     */
    private GridAction stepWithinCoarseCellTowardNeighbor(GridPosition start, GridPosition target,
                                                          MentalMap mentalMap, int scx, int scy, int dir) {
        int minX = scx * coarseStep;
        int minY = scy * coarseStep;
        int w = coarseStep;
        int h = coarseStep;
        int size = w * h;
        ensureLocalBuffers(size);

        Arrays.fill(localBlocked, 0, size, false);
        Arrays.fill(localDist, 0, size, UNREACHABLE);

        // Poblar obstáculos dentro de la macro-celda actual (lookup directo O(S^2) = 625 lookups)
        for (int ly = 0; ly < h; ly++) {
            int wy = minY + ly;
            int rowOff = ly * w;
            for (int lx = 0; lx < w; lx++) {
                if (!mentalMap.isTransitable(new GridPosition(minX + lx, wy))) {
                    localBlocked[rowOff + lx] = true;
                }
            }
        }

        int head = 0;
        int tail = 0;
        GridAction crossAction = CARDINALS[dir];

        // Sembrar las celdas de la frontera interior de (scx, scy) cuyo paso hacia la macro-celda vecina no esté bloqueado
        switch (dir) {
            case 0 -> { // NORTH (ly = 0, cruza a minY - 1)
                for (int lx = 0; lx < w; lx++) {
                    if (!localBlocked[lx] && mentalMap.isTransitable(new GridPosition(minX + lx, minY - 1))) {
                        localDist[lx] = 1;
                        localQueue[tail++] = lx;
                    }
                }
            }
            case 2 -> { // SOUTH (ly = h - 1, cruza a minY + h)
                int rowOff = (h - 1) * w;
                for (int lx = 0; lx < w; lx++) {
                    int idx = rowOff + lx;
                    if (!localBlocked[idx] && mentalMap.isTransitable(new GridPosition(minX + lx, minY + h))) {
                        localDist[idx] = 1;
                        localQueue[tail++] = idx;
                    }
                }
            }
            case 1 -> { // EAST (lx = w - 1, cruza a minX + w)
                for (int ly = 0; ly < h; ly++) {
                    int idx = ly * w + (w - 1);
                    if (!localBlocked[idx] && mentalMap.isTransitable(new GridPosition(minX + w, minY + ly))) {
                        localDist[idx] = 1;
                        localQueue[tail++] = idx;
                    }
                }
            }
            case 3 -> { // WEST (lx = 0, cruza a minX - 1)
                for (int ly = 0; ly < h; ly++) {
                    int idx = ly * w;
                    if (!localBlocked[idx] && mentalMap.isTransitable(new GridPosition(minX - 1, minY + ly))) {
                        localDist[idx] = 1;
                        localQueue[tail++] = idx;
                    }
                }
            }
            default -> {
            }
        }

        if (tail == 0) {
            return null; // Toda la frontera está sellada
        }

        // Propagar BFS dentro de la macro-celda S x S
        while (head < tail) {
            int idx = localQueue[head++];
            int nextD = localDist[idx] + 1;
            int cx = idx % w;
            int cy = idx / w;

            if (cy > 0) {
                int n = idx - w;
                if (!localBlocked[n] && localDist[n] == UNREACHABLE) {
                    localDist[n] = nextD;
                    localQueue[tail++] = n;
                }
            }
            if (cy + 1 < h) {
                int n = idx + w;
                if (!localBlocked[n] && localDist[n] == UNREACHABLE) {
                    localDist[n] = nextD;
                    localQueue[tail++] = n;
                }
            }
            if (cx > 0) {
                int n = idx - 1;
                if (!localBlocked[n] && localDist[n] == UNREACHABLE) {
                    localDist[n] = nextD;
                    localQueue[tail++] = n;
                }
            }
            if (cx + 1 < w) {
                int n = idx + 1;
                if (!localBlocked[n] && localDist[n] == UNREACHABLE) {
                    localDist[n] = nextD;
                    localQueue[tail++] = n;
                }
            }
        }

        int slx = start.getX() - minX;
        int sly = start.getY() - minY;
        if (slx < 0 || slx >= w || sly < 0 || sly >= h) {
            return null;
        }
        int startIdx = sly * w + slx;
        int startD = localDist[startIdx];
        if (startD >= UNREACHABLE) {
            return null; // Muros internos de la macro-celda impiden llegar a esta frontera
        }

        // Si ya estamos en una celda frontera sembrada (dist == 1) y el cruce es seguro, cruzar inmediatamente
        if (startD == 1 && mentalMap.isKnownFree(start.neighbor(crossAction))) {
            return crossAction;
        }

        // Descender por el gradiente exacto del BFS local eligiendo el vecino FREE con menor distancia
        GridAction bestAction = null;
        int bestTargetDist = Integer.MAX_VALUE;
        int bestVisits = Integer.MAX_VALUE;

        for (int d = 0; d < 4; d++) {
            int nlx = slx + DX[d];
            int nly = sly + DY[d];
            if (nlx < 0 || nlx >= w || nly < 0 || nly >= h) {
                continue;
            }
            int nIdx = nly * w + nlx;
            if (localDist[nIdx] >= startD) {
                continue;
            }
            GridAction act = CARDINALS[d];
            GridPosition nbPos = start.neighbor(act);
            if (!mentalMap.isKnownFree(nbPos)) {
                continue;
            }
            int td = nbPos.manhattanDistance(target);
            int visits = mentalMap.getVisitCount(nbPos);
            if (td < bestTargetDist || (td == bestTargetDist && visits < bestVisits)) {
                bestTargetDist = td;
                bestVisits = visits;
                bestAction = act;
            }
        }
        return bestAction;
    }

    /**
     * BFS fino exacto sobre un rectángulo local [boxMinX..boxMaxX, boxMinY..boxMaxY] directamente hacia 'target'.
     * Se usa cuando el buscador ya está en el vecindario 3x3 de macro-celdas del objetivo.
     */
    private GridAction stepByLocalFineBfsToPoint(GridPosition start, GridPosition target, MentalMap mentalMap,
                                                 int minX, int maxX, int minY, int maxY) {
        int w = maxX - minX + 1;
        int h = maxY - minY + 1;
        int size = w * h;
        ensureLocalBuffers(size);

        Arrays.fill(localBlocked, 0, size, false);
        Arrays.fill(localDist, 0, size, UNREACHABLE);

        for (GridPosition obs : mentalMap.getObstacles()) {
            int ox = obs.getX();
            int oy = obs.getY();
            if (ox >= minX && ox <= maxX && oy >= minY && oy <= maxY) {
                localBlocked[(oy - minY) * w + (ox - minX)] = true;
            }
        }

        int tx = target.getX() - minX;
        int ty = target.getY() - minY;
        int sx = start.getX() - minX;
        int sy = start.getY() - minY;
        if (tx < 0 || tx >= w || ty < 0 || ty >= h || sx < 0 || sx >= w || sy < 0 || sy >= h) {
            return null;
        }
        int tIdx = ty * w + tx;
        if (localBlocked[tIdx]) {
            return null;
        }

        int head = 0;
        int tail = 0;
        localDist[tIdx] = 0;
        localQueue[tail++] = tIdx;

        int startIdx = sy * w + sx;
        while (head < tail) {
            int idx = localQueue[head++];
            if (idx == startIdx) {
                break;
            }
            int nextD = localDist[idx] + 1;
            int cx = idx % w;
            int cy = idx / w;

            if (cy > 0) {
                int n = idx - w;
                if (!localBlocked[n] && localDist[n] == UNREACHABLE) {
                    localDist[n] = nextD;
                    localQueue[tail++] = n;
                }
            }
            if (cy + 1 < h) {
                int n = idx + w;
                if (!localBlocked[n] && localDist[n] == UNREACHABLE) {
                    localDist[n] = nextD;
                    localQueue[tail++] = n;
                }
            }
            if (cx > 0) {
                int n = idx - 1;
                if (!localBlocked[n] && localDist[n] == UNREACHABLE) {
                    localDist[n] = nextD;
                    localQueue[tail++] = n;
                }
            }
            if (cx + 1 < w) {
                int n = idx + 1;
                if (!localBlocked[n] && localDist[n] == UNREACHABLE) {
                    localDist[n] = nextD;
                    localQueue[tail++] = n;
                }
            }
        }

        int startD = localDist[startIdx];
        if (startD >= UNREACHABLE) {
            return null;
        }

        GridAction bestAction = null;
        int bestVisits = Integer.MAX_VALUE;
        for (int d = 0; d < 4; d++) {
            int nlx = sx + DX[d];
            int nly = sy + DY[d];
            if (nlx < 0 || nlx >= w || nly < 0 || nly >= h) {
                continue;
            }
            int nIdx = nly * w + nlx;
            if (localDist[nIdx] >= startD) {
                continue;
            }
            GridAction act = CARDINALS[d];
            GridPosition nbPos = start.neighbor(act);
            if (!mentalMap.isKnownFree(nbPos)) {
                continue;
            }
            if (nbPos.equals(target)) {
                return act;
            }
            int visits = mentalMap.getVisitCount(nbPos);
            if (visits < bestVisits) {
                bestVisits = visits;
                bestAction = act;
            }
        }
        return bestAction;
    }

    private void ensureLocalBuffers(int size) {
        if (localDist.length < size) {
            localDist = new int[size];
            localBlocked = new boolean[size];
            localQueue = new int[size];
        }
    }

    // =========================================================================
    // BFS EXACTO 1x1 + A* PARA MAPAS MANEJABLES (M1 100x100 Y ESCENARIOS <= 400x400)
    // =========================================================================

    private boolean isMassiveMap(GridPosition start, GridPosition target, MentalMap mentalMap) {
        int gMinX = Math.min(Math.min(mentalMap.getMinX(), start.getX()), target.getX()) - 1;
        int gMaxX = Math.max(Math.max(mentalMap.getMaxX(), start.getX()), target.getX()) + 1;
        int gMinY = Math.min(Math.min(mentalMap.getMinY(), start.getY()), target.getY()) - 1;
        int gMaxY = Math.max(Math.max(mentalMap.getMaxY(), start.getY()), target.getY()) + 1;

        long gWidth = (long) gMaxX - gMinX + 1L;
        long gHeight = (long) gMaxY - gMinY + 1L;
        if (gWidth <= 0 || gHeight <= 0 || gWidth > BFS_MAX_BOUNDING_AREA) {
            return true;
        }
        return (gWidth * gHeight) > BFS_MAX_BOUNDING_AREA;
    }

    /**
     * A* sobre las celdas {@link CellType#FREE} conocidas hasta alcanzar {@code target}
     * o la mejor celda frontera alcanzable (estilo exploración incremental).
     */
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

    /**
     * Atajo greedy seguro: si un vecino libre inmediato es frontera y reduce estrictamente
     * la heurística BFS respecto a {@code start}, avanza sin esperar a reconstruir un plan A* completo.
     */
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
     * Recalcula el BFS exacto 1×1 solo cuando cambia el objetivo, aparece algún obstáculo nuevo
     * ({@code obstacleCount}) o la envolvente crece fuera de la ventana cacheada.
     */
    private void ensureExactBfsReady(GridPosition start, GridPosition target, MentalMap mentalMap) {
        int gMinX = Math.min(Math.min(mentalMap.getMinX(), start.getX()), target.getX()) - 1;
        int gMaxX = Math.max(Math.max(mentalMap.getMaxX(), start.getX()), target.getX()) + 1;
        int gMinY = Math.min(Math.min(mentalMap.getMinY(), start.getY()), target.getY()) - 1;
        int gMaxY = Math.max(Math.max(mentalMap.getMaxY(), start.getY()), target.getY()) + 1;

        int obsCount = mentalMap.getObstacleCount();
        if (heuristicMode == HeuristicMode.BFS_EXACT
                && target.equals(cachedTarget)
                && obsCount == cachedObstacleCount
                && gMinX >= winMinX && gMaxX <= winMaxX
                && gMinY >= winMinY && gMaxY <= winMaxY) {
            return;
        }

        computeExactBfs(target, mentalMap, gMinX, gMaxX, gMinY, gMaxY);
        heuristicMode = HeuristicMode.BFS_EXACT;
        cachedTarget = target;
        cachedObstacleCount = obsCount;
    }

    private void ensureWindowBuffers(int size) {
        if (winDist.length < size) {
            winDist = new int[size];
            winBlocked = new boolean[size];
        }
        if (exactBfsQueue.length < size) {
            exactBfsQueue = new int[size];
        }
    }

    /**
     * BFS inverso exacto 1×1 desde {@code target} sobre arrays primitivos ({@code winDist}, {@code winBlocked})
     * asumiendo transitables las celdas {@code UNKNOWN}, evitando crear objetos durante la búsqueda.
     */
    private void computeExactBfs(GridPosition target, MentalMap mentalMap,
                                 int minX, int maxX, int minY, int maxY) {
        bfsComputations++;
        int w = maxX - minX + 1;
        int h = maxY - minY + 1;
        int size = w * h;
        ensureWindowBuffers(size);

        winMinX = minX;
        winMaxX = maxX;
        winMinY = minY;
        winMaxY = maxY;
        winW = w;
        winH = h;

        Arrays.fill(winBlocked, 0, size, false);
        for (GridPosition obs : mentalMap.getObstacles()) {
            int ox = obs.getX();
            int oy = obs.getY();
            if (ox >= minX && ox <= maxX && oy >= minY && oy <= maxY) {
                winBlocked[(oy - minY) * w + (ox - minX)] = true;
            }
        }
        Arrays.fill(winDist, 0, size, UNREACHABLE);

        int tx = target.getX() - minX;
        int ty = target.getY() - minY;
        if (tx < 0 || tx >= w || ty < 0 || ty >= h) {
            return;
        }
        int tIdx = ty * w + tx;
        if (winBlocked[tIdx]) {
            return;
        }

        int head = 0;
        int tail = 0;
        winDist[tIdx] = 0;
        exactBfsQueue[tail++] = tIdx;

        while (head < tail) {
            int idx = exactBfsQueue[head++];
            int nextD = winDist[idx] + 1;
            int cx = idx % w;
            int cy = idx / w;

            if (cy > 0) {
                int n = idx - w;
                if (!winBlocked[n] && winDist[n] == UNREACHABLE) {
                    winDist[n] = nextD;
                    exactBfsQueue[tail++] = n;
                }
            }
            if (cy + 1 < h) {
                int n = idx + w;
                if (!winBlocked[n] && winDist[n] == UNREACHABLE) {
                    winDist[n] = nextD;
                    exactBfsQueue[tail++] = n;
                }
            }
            if (cx > 0) {
                int n = idx - 1;
                if (!winBlocked[n] && winDist[n] == UNREACHABLE) {
                    winDist[n] = nextD;
                    exactBfsQueue[tail++] = n;
                }
            }
            if (cx + 1 < w) {
                int n = idx + 1;
                if (!winBlocked[n] && winDist[n] == UNREACHABLE) {
                    winDist[n] = nextD;
                    exactBfsQueue[tail++] = n;
                }
            }
        }
    }

    private int h(GridPosition position, GridPosition target) {
        if (heuristicMode != HeuristicMode.BFS_EXACT) {
            return position.manhattanDistance(target);
        }
        int x = position.getX();
        int y = position.getY();
        if (x >= winMinX && x <= winMaxX && y >= winMinY && y <= winMaxY) {
            return winDist[(y - winMinY) * winW + (x - winMinX)];
        }
        return UNREACHABLE;
    }

    public void clearPlan() {
        currentPlan.clear();
        expectedPosition = null;
        cachedObstacleCount = -1;
        coarseDistDirty = true;
    }

    public List<GridAction> getRemainingPlan() {
        return Collections.unmodifiableList(new ArrayList<>(currentPlan));
    }

    public int getReplanCount() { return replanCount; }
    public int getTotalExpandedNodes() { return totalExpandedNodes; }
    public int getBfsComputations() { return bfsComputations; }
    public boolean isBfsHeuristicActive() { return heuristicMode == HeuristicMode.BFS_EXACT || heuristicMode == HeuristicMode.COARSE_BFS; }
    public HeuristicMode getHeuristicMode() { return heuristicMode; }
    public String getHeuristicModeLabel() { return heuristicMode.getLabel(); }
    public int getCoarseStep() { return coarseStep; }

    /**
     * Devuelve una copia ligera de las macro-celdas con aristas dirigidas selladas ({cx, cy, mask}).
     */
    public List<int[]> getBlockedCoarseEdgesSnapshot() {
        int dim = this.coarseDim;
        byte[] edges = this.coarseBlockedEdges;
        if (dim <= 0 || edges == null || edges.length < dim * dim) {
            return List.of();
        }
        List<int[]> res = new ArrayList<>();
        for (int cy = 0; cy < dim; cy++) {
            int rowOff = cy * dim;
            for (int cx = 0; cx < dim; cx++) {
                int mask = edges[rowOff + cx] & 0x0F;
                if (mask != 0) {
                    res.add(new int[]{cx, cy, mask});
                }
            }
        }
        return res;
    }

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
