package com.mycompany.agentesp3.navigation;

import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridBumpers;
import com.mycompany.agentesp3.model.grid.GridPosition;
import java.util.HashSet;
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

    public void testLargeConcaveUWallNoPingPongInManhattanMode() {
        MentalMap map = new MentalMap();
        PathPlanner planner = new PathPlanner();

        GridPosition start = new GridPosition(500, 500);
        GridPosition target = new GridPosition(300, 500);
        map.registerTarget(new GridPosition(9990, 9990));

        Set<GridPosition> uWall = new HashSet<>();
        for (int y = 420; y <= 580; y++) {
            uWall.add(new GridPosition(450, y));
        }
        for (int x = 450; x <= 510; x++) {
            uWall.add(new GridPosition(x, 420));
            uWall.add(new GridPosition(x, 580));
        }

        long t0 = System.currentTimeMillis();
        GridPosition current = start;
        int steps = 0;
        while (!current.equals(target) && steps < 1000) {
            GridBumpers bumpers = senseBumpers(current, 10000, 10000, uWall);
            map.updateFromPerceptions(current, bumpers);
            Optional<GridAction> act = planner.findNextAction(current, target, map);
            assertTrue(act.isPresent(), "Debe existir ruta bordeando muro en U");
            assertTrue(bumpers.isSafe(act.get()), "Nunca debe colisionar contra muro en U");
            current = current.neighbor(act.get());
            steps++;
        }
        long elapsedMs = System.currentTimeMillis() - t0;

        assertTrue(!planner.isBfsHeuristicActive(), "Debe mantenerse en modo Manhattan O(1)");
        assertTrue(current.equals(target), "Debe alcanzar el objetivo tras rodear el muro en U");
        assertTrue(steps < 650, "Debe rodear el muro en U sin ping-pong (pasos=" + steps + ")");
        assertTrue(planner.getTotalExpandedNodes() < 15_000,
                "Nodos A* acotados sin efecto cortacésped (nodos=" + planner.getTotalExpandedNodes() + ")");
        assertTrue(elapsedMs < 1000, "Rodeo en U debe tardar < 1s (tardó " + elapsedMs + " ms)");
    }

    public void testDoubleConcaveWallsInManhattanMode() {
        MentalMap map = new MentalMap();
        PathPlanner planner = new PathPlanner();

        GridPosition start = new GridPosition(600, 500);
        GridPosition target = new GridPosition(200, 500);
        map.registerTarget(new GridPosition(9990, 9990));

        Set<GridPosition> walls = new HashSet<>();
        // Primer muro en U en x=500..540
        for (int y = 440; y <= 560; y++) {
            walls.add(new GridPosition(500, y));
        }
        for (int x = 500; x <= 540; x++) {
            walls.add(new GridPosition(x, 440));
            walls.add(new GridPosition(x, 560));
        }
        // Segundo muro en U en x=320..360
        for (int y = 450; y <= 550; y++) {
            walls.add(new GridPosition(320, y));
        }
        for (int x = 320; x <= 360; x++) {
            walls.add(new GridPosition(x, 450));
            walls.add(new GridPosition(x, 550));
        }

        GridPosition current = start;
        int steps = 0;
        while (!current.equals(target) && steps < 1500) {
            GridBumpers bumpers = senseBumpers(current, 10000, 10000, walls);
            map.updateFromPerceptions(current, bumpers);
            Optional<GridAction> act = planner.findNextAction(current, target, map);
            assertTrue(act.isPresent(), "Debe existir ruta atravesando dos muros en U");
            assertTrue(bumpers.isSafe(act.get()), "Nunca debe colisionar contra los muros en U");
            current = current.neighbor(act.get());
            steps++;
        }

        assertTrue(!planner.isBfsHeuristicActive(), "Debe mantenerse en modo Manhattan O(1)");
        assertTrue(current.equals(target), "Debe alcanzar el objetivo tras superar ambos muros en U");
        assertTrue(steps < 950, "Debe superar ambos muros en U sin ping-pong (pasos=" + steps + ")");
        assertTrue(planner.getTotalExpandedNodes() < 15_000,
                "Nodos A* mínimos gracias a DistBug (nodos=" + planner.getTotalExpandedNodes() + ")");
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
