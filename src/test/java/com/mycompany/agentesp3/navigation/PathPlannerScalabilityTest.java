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
 * a mapas masivos M1 (100x100) y M3 (10.000x10.000) con barreras grandes y laberintos conectados.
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
        assertTrue(planner.getHeuristicMode() == PathPlanner.HeuristicMode.BFS_EXACT,
                "En mapa 10x10 debe usar BFS exacto 1x1");
        assertTrue(totalSteps < 70, "La navegación multiobjetivo debe ser eficiente (pasos=" + totalSteps + ")");
    }

    public void testMassiveMapM3_10000x10000_LocalWall() {
        MentalMap map = new MentalMap();
        PathPlanner planner = new PathPlanner();

        GridPosition start = new GridPosition(5, 5);
        GridPosition target = new GridPosition(9995, 9995);
        map.registerTarget(target);

        long t0 = System.currentTimeMillis();
        GridPosition current = start;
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

        assertTrue(planner.getHeuristicMode() == PathPlanner.HeuristicMode.COARSE_BFS,
                "En 10.000x10.000 debe activar BFS jerárquico en rejilla gruesa (actual=" + planner.getHeuristicMode() + ")");
        assertTrue(current.manhattanDistance(target) < start.manhattanDistance(target) - 180,
                "Debe avanzar de forma directa hacia la meta rodeando el muro local");
        assertTrue(elapsedMs < 500, "200 pasos en M3 deben tardar < 500 ms (tardó " + elapsedMs + " ms)");
    }

    public void testMassiveMapM3_DeepUTrapEscapeWithoutLawnmower() {
        MentalMap map = new MentalMap();
        PathPlanner planner = new PathPlanner();

        // Trampa en U profunda (40x40) abierta hacia el Oeste mientras el objetivo está 9.000 celdas al Este
        Set<GridPosition> uTrap = new HashSet<>();
        for (int y = 480; y <= 520; y++) {
            uTrap.add(new GridPosition(530, y));
        }
        for (int x = 490; x <= 530; x++) {
            uTrap.add(new GridPosition(x, 480));
            uTrap.add(new GridPosition(x, 520));
        }

        GridPosition current = new GridPosition(500, 500);
        GridPosition target = new GridPosition(9500, 500);
        map.registerTarget(target);

        long t0 = System.currentTimeMillis();
        int steps = 0;
        while (current.getX() <= 540 && steps < 450) {
            GridBumpers bumpers = senseBumpers(current, 10000, 10000, uTrap);
            map.updateFromPerceptions(current, bumpers);
            Optional<GridAction> act = planner.findNextAction(current, target, map);
            assertTrue(act.isPresent(), "Debe encontrar salida de la trampa en U en M3");
            assertTrue(bumpers.isSafe(act.get()), "Nunca debe colisionar contra la trampa en U");
            current = current.neighbor(act.get());
            steps++;
        }
        long elapsedMs = System.currentTimeMillis() - t0;

        assertTrue(current.getX() > 540,
                "Debe escapar y rodear la trampa en U 40x40 en <450 pasos (pos=" + current + ", pasos=" + steps + ")");
        assertTrue(elapsedMs < 1000,
                "El escape en M3 debe tardar <1s (tardó " + elapsedMs + " ms)");
    }

    public void testMassiveMapM3_GiantBarrier300x200_LikeRealServer() {
        MentalMap map = new MentalMap();
        PathPlanner planner = new PathPlanner();

        // Réplica de la barrera cóncava real observada en M3 (~250x160) bloqueando el avance al Norte
        Set<GridPosition> giantU = new HashSet<>();
        for (int x = 1150; x <= 1400; x++) {
            giantU.add(new GridPosition(x, 4699));
        }
        for (int y = 4699; y <= 4860; y++) {
            giantU.add(new GridPosition(1400, y));
            giantU.add(new GridPosition(1150, y));
        }

        GridPosition current = new GridPosition(1224, 4824);
        GridPosition target = new GridPosition(1474, 1574);
        map.registerTarget(target);

        long t0 = System.currentTimeMillis();
        int steps = 0;
        while (current.getY() >= 4650 && steps < 2500) {
            GridBumpers bumpers = senseBumpers(current, 10000, 10000, giantU);
            map.updateFromPerceptions(current, bumpers);
            Optional<GridAction> act = planner.findNextAction(current, target, map);
            assertTrue(act.isPresent(), "Debe escapar de la barrera gigante 250x160");
            assertTrue(bumpers.isSafe(act.get()), "Acción segura en barrera gigante");
            current = current.neighbor(act.get());
            steps++;
        }
        long elapsedMs = System.currentTimeMillis() - t0;

        assertTrue(current.getY() < 4650,
                "Debe superar la barrera 250x160 en <2.500 pasos sin efecto yo-yo (pos=" + current + ", pasos=" + steps + ")");
        assertTrue(elapsedMs < 1000,
                "El rodeo de barrera 250x160 debe tardar <1s (tardó " + elapsedMs + " ms)");
    }

    public void testMassiveMapM3_ConnectedMazeToBorderX0_50x50Scale() {
        MentalMap map = new MentalMap();
        PathPlanner planner = new PathPlanner();

        // Réplica fiel del escenario real de M3 que rompió Bug2:
        // Muro horizontal conectado desde x=0 hasta x=1399 (y=5300..5349), cerrado al oeste contra el borde x=0,
        // con único paso abierto al ESTE en x >= 1400. Bug2 elegía oeste y caminaba >10.000 pasos hasta x=0.
        Set<GridPosition> mazeWalls = new HashSet<>();
        for (int x = 0; x < 1400; x++) {
            mazeWalls.add(new GridPosition(x, 5349));
            mazeWalls.add(new GridPosition(x, 5300));
        }
        for (int y = 5300; y <= 5349; y++) {
            mazeWalls.add(new GridPosition(1399, y));
        }
        // Pared secundaria bloqueando también el norte a la derecha para probar equilibrio multi-rama
        for (int x = 1400; x <= 1550; x++) {
            mazeWalls.add(new GridPosition(x, 5050));
        }

        GridPosition current = new GridPosition(1250, 5360);
        GridPosition target = new GridPosition(1224, 4824);
        map.registerTarget(target);

        long t0 = System.currentTimeMillis();
        int steps = 0;
        while (!current.equals(target) && steps < 4000) {
            GridBumpers bumpers = senseBumpers(current, 10000, 10000, mazeWalls);
            map.updateFromPerceptions(current, bumpers);
            Optional<GridAction> act = planner.findNextAction(current, target, map);
            assertTrue(act.isPresent(), "Debe resolver laberinto conectado a x=0");
            assertTrue(bumpers.isSafe(act.get()), "Nunca colisiona en laberinto conectado");
            current = current.neighbor(act.get());
            steps++;
        }
        long elapsedMs = System.currentTimeMillis() - t0;

        assertTrue(current.equals(target),
                "Coarse-BFS debe equilibrar ramas y salir por el este sin ir hasta x=0 (pos=" + current + ", pasos=" + steps + ")");
        assertTrue(steps < 2800,
                "Debe llegar en <2.800 pasos en lugar de los 13.700+ de Bug2 (actual=" + steps + ")");
        assertTrue(elapsedMs < 1500,
                "Resolución del laberinto M3 debe tardar <1.5s (tardó " + elapsedMs + " ms)");
    }

    public void testMassiveMapM3_DiagonalAnd600CellWall() {
        MentalMap map = new MentalMap();
        PathPlanner planner = new PathPlanner();

        Set<GridPosition> walls = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            walls.add(new GridPosition(500 + i, 500 + i));
            walls.add(new GridPosition(501 + i, 500 + i));
        }
        for (int x = 1000; x <= 1600; x++) {
            walls.add(new GridPosition(x, 450));
        }

        GridPosition current = new GridPosition(450, 600);
        GridPosition target = new GridPosition(1300, 300);
        map.registerTarget(target);

        int steps = 0;
        while (!current.equals(target) && steps < 4000) {
            GridBumpers bumpers = senseBumpers(current, 10000, 10000, walls);
            map.updateFromPerceptions(current, bumpers);
            Optional<GridAction> act = planner.findNextAction(current, target, map);
            assertTrue(act.isPresent(), "Debe sortear muro diagonal + muro de 600 celdas");
            assertTrue(bumpers.isSafe(act.get()), "Nunca colisiona en diagonal/600");
            current = current.neighbor(act.get());
            steps++;
        }

        assertTrue(current.equals(target),
                "Debe alcanzar la meta tras muro diagonal + barrera 600 celdas en <4.000 pasos (pos=" + current + ", pasos=" + steps + ")");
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
