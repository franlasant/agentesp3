package com.mycompany.agentesp3.navigation;

import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridBumpers;
import com.mycompany.agentesp3.model.grid.GridPosition;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Tests de navegación multiobjetivo (persistencia del MentalMap) y escalabilidad
 * a mapas masivos M1 (100x100) y M3 (10.000x10.000).
 */
public class PathPlannerScalabilityTest {

    public void testMultiObjectivePersistentMapWithObstacles() {
        MentalMap map = new MentalMap();
        PathPlanner planner = new PathPlanner();

        Set<GridPosition> walls = Set.of(
                new GridPosition(4, 1), new GridPosition(4, 2), new GridPosition(4, 3),
                new GridPosition(4, 4), new GridPosition(4, 5), new GridPosition(3, 5),
                new GridPosition(2, 5)
        );
        int width = 10, height = 10;
        GridPosition current = new GridPosition(1, 3);

        List<GridPosition> targets = List.of(
                new GridPosition(7, 3),
                new GridPosition(1, 8),
                new GridPosition(8, 8)
        );

        int totalSteps = 0;
        for (GridPosition target : targets) {
            int legSteps = 0;
            while (!current.equals(target) && legSteps < 100) {
                GridBumpers bumpers = senseBumpers(current, width, height, walls);
                map.updateFromPerceptions(current, bumpers);
                Optional<GridAction> next = planner.findNextAction(current, target, map);
                assertTrue(next.isPresent(), "Debe existir camino hacia " + target);
                assertTrue(bumpers.isSafe(next.get()), "Nunca debe elegir una dirección bloqueada");
                current = current.neighbor(next.get());
                legSteps++;
                totalSteps++;
            }
            assertTrue(current.equals(target), "Debe alcanzar el objetivo " + target);
        }
        assertTrue(planner.isBfsHeuristicActive(), "En mapa 10x10 debe usar heurística BFS");
        assertTrue(totalSteps < 70, "La navegación multiobjetivo debe ser eficiente (pasos=" + totalSteps + ")");
    }

    public void testMassiveMapM3_10000x10000_AutomaticManhattanFallback() {
        MentalMap map = new MentalMap();
        PathPlanner planner = new PathPlanner();

        GridPosition start = new GridPosition(5, 5);
        GridPosition target = new GridPosition(9995, 9995);
        map.registerTarget(target);

        long t0 = System.currentTimeMillis();
        GridPosition current = start;
        // Simulamos 200 pasos hacia la meta en un mundo 10.000x10.000 con un muro local en medio
        Set<GridPosition> localWall = Set.of(
                new GridPosition(15, 4), new GridPosition(15, 5), new GridPosition(15, 6), new GridPosition(15, 7)
        );
        for (int i = 0; i < 200; i++) {
            GridBumpers bumpers = senseBumpers(current, 10000, 10000, localWall);
            map.updateFromPerceptions(current, bumpers);
            Optional<GridAction> act = planner.findNextAction(current, target, map);
            assertTrue(act.isPresent(), "Debe planificar en mapa 10.000x10.000");
            assertTrue(bumpers.isSafe(act.get()), "Acción segura en M3");
            current = current.neighbor(act.get());
        }
        long elapsedMs = System.currentTimeMillis() - t0;

        assertTrue(!planner.isBfsHeuristicActive(), "En 10.000x10.000 debe activar fallback Manhattan O(1)");
        assertTrue(current.manhattanDistance(target) < start.manhattanDistance(target) - 180,
                "Debe avanzar de forma directa hacia la meta rodeando el muro local");
        assertTrue(elapsedMs < 1000, "200 pasos en M3 10.000x10.000 deben tardar < 1s (tardó " + elapsedMs + " ms)");
    }

    private GridBumpers senseBumpers(GridPosition pos, int width, int height, Set<GridPosition> walls) {
        return new GridBumpers(
                isBlocked(pos.neighbor(GridAction.MOVE_NORTH), width, height, walls),
                isBlocked(pos.neighbor(GridAction.MOVE_EAST), width, height, walls),
                isBlocked(pos.neighbor(GridAction.MOVE_SOUTH), width, height, walls),
                isBlocked(pos.neighbor(GridAction.MOVE_WEST), width, height, walls)
        );
    }

    private boolean isBlocked(GridPosition p, int w, int h, Set<GridPosition> walls) {
        return p.getX() < 0 || p.getX() >= w || p.getY() < 0 || p.getY() >= h || walls.contains(p);
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
