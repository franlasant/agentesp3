package com.mycompany.agentesp3.api;

import com.mycompany.agentesp3.model.RescueChallengeInfo;
import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.RescueRole;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.model.RunStatus;
import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridBumpers;
import com.mycompany.agentesp3.model.grid.GridEnergy;
import com.mycompany.agentesp3.model.grid.GridPosition;
import com.mycompany.agentesp3.model.grid.GridState;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Simulador en memoria fiel a la especificación oficial de DBA Lab (Práctica 3 · Rescate en Grid).
 *
 * Aplica todas las reglas de negocio del servidor real:
 * - Validación obligatoria de Santa antes de cualquier percepción/movimiento (RESCUE_VALIDATION_REQUIRED).
 * - Sorteo de candidato configurable (permite probar RESCUE_CANDIDATE_REJECTED).
 * - Secuencia estricta de objetivos FIRST -> 8 renos (CONFIRM con id + posición oficial) -> CABIN.
 * - Comprobación final de entrega (grid.rescue.deliver -> SUCCEEDED / RESCUE_DELIVERED).
 * - Consumo de energía finita y detección de colisión contra muros/bordes.
 */
public class MockRescueBackend implements RescueBackend {

    private final RescueChallengeInfo challengeInfo;
    private final int width;
    private final int height;
    private final Set<GridPosition> obstacles;
    private final GridPosition startPosition;
    private final List<RescueObjective> reindeerObjectives;
    private final RescueObjective cabinObjective;
    private final boolean finiteEnergy;
    private final int initialEnergy;
    private final boolean rejectCandidate;
    private volatile long stepDelayMs;

    private final AtomicLong runIdSeq = new AtomicLong(100);
    private final AtomicLong actionIdSeq = new AtomicLong(1);
    private volatile Consumer<String> eventListener;

    // Estado del run activo
    private long activeRunId = -1L;
    private RunStatus runStatus = RunStatus.UNKNOWN;
    private String reasonCode = "NONE";
    private boolean validated = false;
    private int currentObjectiveIndex = -1; // -1 = NONE, 0..7 = reindeer, 8 = CABIN
    private boolean allReindeerConfirmed = false;
    private GridPosition agentPos;
    private int remainingEnergy;

    public MockRescueBackend(String name, int width, int height, Set<GridPosition> obstacles,
                             GridPosition startPosition, List<GridPosition> reindeerPositions,
                             GridPosition cabinPosition, boolean finiteEnergy, int initialEnergy,
                             boolean rejectCandidate, long stepDelayMs) {
        this.width = width;
        this.height = height;
        this.obstacles = new HashSet<>(obstacles);
        this.startPosition = startPosition;
        this.finiteEnergy = finiteEnergy;
        this.initialEnergy = initialEnergy;
        this.rejectCandidate = rejectCandidate;
        this.stepDelayMs = Math.max(0L, stepDelayMs);

        this.reindeerObjectives = new ArrayList<>();
        for (int i = 0; i < reindeerPositions.size(); i++) {
            this.reindeerObjectives.add(new RescueObjective(
                    RescueObjective.Kind.REINDEER, i + 1, reindeerPositions.get(i)));
        }
        this.cabinObjective = new RescueObjective(
                RescueObjective.Kind.CABIN, reindeerPositions.size() + 1, cabinPosition);

        Map<RescueRole, RescueChallengeInfo.ParticipantInfo> parts = new EnumMap<>(RescueRole.class);
        parts.put(RescueRole.SANTA, new RescueChallengeInfo.ParticipantInfo(
                RescueRole.SANTA, 1L, "SANTA", false,
                Set.of(), Set.of("grid.rescue.validate", "grid.rescue.deliver")));
        parts.put(RescueRole.RUDOLPH, new RescueChallengeInfo.ParticipantInfo(
                RescueRole.RUDOLPH, 2L, "RUDOLPH", false,
                Set.of("grid.rescue.objective"), Set.of("grid.rescue.next-objective")));
        parts.put(RescueRole.PRINCIPAL, new RescueChallengeInfo.ParticipantInfo(
                RescueRole.PRINCIPAL, 3L, "PRINCIPAL", true,
                finiteEnergy ? Set.of("grid.position", "grid.bumpers", "grid.energy")
                        : Set.of("grid.position", "grid.bumpers"),
                Set.of("grid.move.north", "grid.move.east", "grid.move.south", "grid.move.west")));
        this.challengeInfo = new RescueChallengeInfo(900L, name, "MOCK_RESCUE", "GRID_2D", "RESCUE", parts);
    }

    /**
     * Escenario 1: Rovaniemi 15x15 con muros en U, pasillos y 8 renos + cabaña.
     */
    public static MockRescueBackend createScenario(int scenarioNumber, long stepDelayMs) {
        return switch (scenarioNumber) {
            case 2 -> createArcticMaze25x25(stepDelayMs);
            case 3 -> createMassiveM1_100x100(stepDelayMs);
            case 4 -> createMassiveMazeM2_600x600(stepDelayMs);
            default -> createRovaniemi15x15(stepDelayMs);
        };
    }

    public static MockRescueBackend createRovaniemi15x15(long stepDelayMs) {
        String[] map = {
            "...............",
            "...#####.......",
            ".......#.......",
            "...#...#..###..",
            "...#...#....#..",
            "...#####....#..",
            "............#..",
            ".######........",
            "......#..####..",
            "......#..#.....",
            "..##..#..#.....",
            "..##.....#..##.",
            ".........#.....",
            "....######.....",
            "..............."
        };
        Set<GridPosition> obs = parseAsciiObstacles(map);
        List<GridPosition> reindeer = List.of(
                new GridPosition(2, 1),
                new GridPosition(5, 3),
                new GridPosition(11, 2),
                new GridPosition(13, 6),
                new GridPosition(1, 9),
                new GridPosition(5, 11),
                new GridPosition(11, 10),
                new GridPosition(13, 13)
        );
        return new MockRescueBackend(
                "Simulación #1 - Rovaniemi 15x15 (8 renos + cabaña)",
                15, 15, obs, new GridPosition(0, 0), reindeer, new GridPosition(7, 14),
                true, 260, false, stepDelayMs);
    }

    public static MockRescueBackend createArcticMaze25x25(long stepDelayMs) {
        Set<GridPosition> obs = new HashSet<>();
        for (int y = 2; y <= 18; y++) if (y != 10) obs.add(new GridPosition(7, y));
        for (int y = 5; y <= 22; y++) if (y != 14) obs.add(new GridPosition(16, y));
        for (int x = 2; x <= 14; x++) if (x != 9) obs.add(new GridPosition(x, 12));
        for (int x = 10; x <= 22; x++) if (x != 19) obs.add(new GridPosition(x, 6));
        List<GridPosition> reindeer = List.of(
                new GridPosition(3, 4),
                new GridPosition(11, 3),
                new GridPosition(20, 4),
                new GridPosition(22, 10),
                new GridPosition(12, 16),
                new GridPosition(3, 18),
                new GridPosition(10, 22),
                new GridPosition(22, 22)
        );
        return new MockRescueBackend(
                "Simulación #2 - Korvatunturi 25x25 (Laberinto Ártico)",
                25, 25, obs, new GridPosition(1, 1), reindeer, new GridPosition(23, 1),
                true, 500, false, stepDelayMs);
    }

    public static MockRescueBackend createMassiveM1_100x100(long stepDelayMs) {
        Set<GridPosition> obs = new HashSet<>();
        for (int y = 10; y <= 85; y++) if (y != 45 && y != 70) obs.add(new GridPosition(33, y));
        for (int y = 15; y <= 90; y++) if (y != 30 && y != 60) obs.add(new GridPosition(66, y));
        for (int x = 20; x <= 80; x++) if (x != 50) obs.add(new GridPosition(x, 50));
        List<GridPosition> reindeer = List.of(
                new GridPosition(12, 12),
                new GridPosition(25, 75),
                new GridPosition(48, 22),
                new GridPosition(55, 78),
                new GridPosition(82, 18),
                new GridPosition(90, 48),
                new GridPosition(85, 88),
                new GridPosition(15, 92)
        );
        return new MockRescueBackend(
                "Simulación #3 - Mapa M1 100x100 (Escala Práctica 3)",
                100, 100, obs, new GridPosition(2, 2), reindeer, new GridPosition(95, 95),
                false, 10000, false, stepDelayMs);
    }

    /**
     * Escenario 4: Laberinto masivo 600x600 (>160.000 celdas -> activa BFS-Coarse jerárquico)
     * con muros conectados al borde x=0 y barreras en U profundas, 8 renos + cabaña y energía finita.
     */
    public static MockRescueBackend createMassiveMazeM2_600x600(long stepDelayMs) {
        Set<GridPosition> obs = new HashSet<>();
        // Muro conectado desde x=0 hasta x=440 (obliga a balancear ramas y salir por el este)
        for (int x = 0; x <= 440; x++) obs.add(new GridPosition(x, 420));
        // Muro conectado desde x=160 hasta x=599 (obliga a cruzar por el oeste)
        for (int x = 160; x < 600; x++) obs.add(new GridPosition(x, 260));
        // Barrera cóncava en U grande (180x90) en la zona norte
        for (int x = 200; x <= 380; x++) obs.add(new GridPosition(x, 110));
        for (int y = 110; y <= 200; y++) {
            obs.add(new GridPosition(200, y));
            obs.add(new GridPosition(380, y));
        }
        // Muro vertical con paso intermedio en la zona sur
        for (int y = 420; y < 560; y++) obs.add(new GridPosition(280, y));

        List<GridPosition> reindeer = List.of(
                new GridPosition(300, 480),
                new GridPosition(500, 350),
                new GridPosition(290, 320),
                new GridPosition(90, 200),
                new GridPosition(290, 160),
                new GridPosition(500, 140),
                new GridPosition(300, 60),
                new GridPosition(540, 520)
        );
        return new MockRescueBackend(
                "Simulación #4 - Laberinto Masivo 600x600 (BFS-Coarse Jerárquico)",
                600, 600, obs, new GridPosition(60, 520), reindeer, new GridPosition(60, 60),
                true, 6500, false, stepDelayMs);
    }

    private static Set<GridPosition> parseAsciiObstacles(String[] rows) {
        Set<GridPosition> set = new HashSet<>();
        for (int y = 0; y < rows.length; y++) {
            for (int x = 0; x < rows[y].length(); x++) {
                if (rows[y].charAt(x) == '#') {
                    set.add(new GridPosition(x, y));
                }
            }
        }
        return set;
    }

    private void logEvent(String msg) {
        System.out.println("[MockDBALab] " + msg);
        Consumer<String> l = eventListener;
        if (l != null) {
            l.accept(msg);
        }
    }

    private void sleepStepIfNeeded() {
        if (stepDelayMs > 0) {
            try {
                Thread.sleep(stepDelayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public RescueChallengeInfo getChallengeInfo() {
        return challengeInfo;
    }

    @Override
    public void setEventListener(Consumer<String> listener) {
        this.eventListener = listener;
    }

    @Override
    public int getKnownWorldWidth() {
        return width;
    }

    @Override
    public int getKnownWorldHeight() {
        return height;
    }

    @Override
    public long getStepDelayMs() {
        return stepDelayMs;
    }

    @Override
    public void setStepDelayMs(long delayMs) {
        this.stepDelayMs = Math.max(0L, delayMs);
    }

    @Override
    public synchronized RunControl startRun() {
        this.activeRunId = runIdSeq.incrementAndGet();
        this.runStatus = RunStatus.ACTIVE;
        this.reasonCode = "RESCUE_VALIDATION_REQUIRED";
        this.validated = false;
        this.currentObjectiveIndex = -1;
        this.allReindeerConfirmed = false;
        this.agentPos = startPosition;
        this.remainingEnergy = initialEnergy;
        RunControl ctrl = currentControl("APPLIED");
        logEvent("POST /runs -> " + ctrl);
        return ctrl;
    }

    @Override
    public synchronized RunControl santaValidate(long runId) throws DbaException {
        requireActiveRun(runId);
        if (validated) {
            failRun("RESCUE_OUT_OF_SEQUENCE");
            return currentControl("REJECTED");
        }
        if (rejectCandidate) {
            failRun("RESCUE_CANDIDATE_REJECTED");
            RunControl ctrl = currentControl("APPLIED");
            logEvent("SANTA grid.rescue.validate -> RECHAZADO (" + ctrl + ")");
            return ctrl;
        }
        validated = true;
        reasonCode = "NONE";
        RunControl ctrl = currentControl("APPLIED");
        logEvent("SANTA grid.rescue.validate -> ACEPTADO (" + ctrl + ")");
        return ctrl;
    }

    @Override
    public synchronized RunControl santaDeliver(long runId) throws DbaException {
        requireActiveRun(runId);
        if (!validated || !allReindeerConfirmed || !agentPos.equals(cabinObjective.getPosition())) {
            failRun("RESCUE_DELIVERY_INVALID");
            return currentControl("REJECTED");
        }
        this.runStatus = RunStatus.SUCCEEDED;
        this.reasonCode = "RESCUE_DELIVERED";
        RunControl ctrl = currentControl("APPLIED");
        logEvent("SANTA grid.rescue.deliver -> " + ctrl);
        return ctrl;
    }

    @Override
    public synchronized RunControl rudolphActivateFirst(long runId) throws DbaException {
        requireActiveRun(runId);
        if (!validated) {
            failRun("RESCUE_VALIDATION_REQUIRED");
            throw new DbaException(409, "RUN_NOT_ACTIVE", "Validación requerida antes de operar.");
        }
        if (currentObjectiveIndex != -1) {
            failRun("RESCUE_OUT_OF_SEQUENCE");
            return currentControl("REJECTED");
        }
        currentObjectiveIndex = 0;
        RunControl ctrl = currentControl("APPLIED");
        logEvent("RUDOLPH grid.rescue.next-objective(FIRST) -> activado " + reindeerObjectives.get(0));
        return ctrl;
    }

    @Override
    public synchronized RunControl rudolphConfirmAndAdvance(long runId, int objectiveId) throws DbaException {
        requireActiveRun(runId);
        if (!validated || currentObjectiveIndex < 0 || currentObjectiveIndex >= reindeerObjectives.size()) {
            failRun("RESCUE_OUT_OF_SEQUENCE");
            return currentControl("REJECTED");
        }
        RescueObjective current = reindeerObjectives.get(currentObjectiveIndex);
        if (current.getId() != objectiveId || !agentPos.equals(current.getPosition())) {
            failRun("RESCUE_WRONG_POSITION");
            return currentControl("REJECTED");
        }
        currentObjectiveIndex++;
        if (currentObjectiveIndex == reindeerObjectives.size()) {
            allReindeerConfirmed = true;
            logEvent("RUDOLPH grid.rescue.next-objective(CONFIRM id=" + objectiveId + ") -> todos los renos recogidos, CABIN activada en " + cabinObjective.getPosition());
        } else {
            logEvent("RUDOLPH grid.rescue.next-objective(CONFIRM id=" + objectiveId + ") -> siguiente " + reindeerObjectives.get(currentObjectiveIndex));
        }
        return currentControl("APPLIED");
    }

    @Override
    public synchronized RescueObjective rudolphReadObjective(long runId) throws DbaException {
        requireActiveRun(runId);
        if (!validated) {
            failRun("RESCUE_VALIDATION_REQUIRED");
            throw new DbaException(409, "RUN_NOT_ACTIVE", "Lectura antes de validar cierra el run.");
        }
        if (currentObjectiveIndex < 0) {
            return RescueObjective.none();
        }
        if (currentObjectiveIndex < reindeerObjectives.size()) {
            return reindeerObjectives.get(currentObjectiveIndex);
        }
        return cabinObjective;
    }

    @Override
    public synchronized GridState principalReadSensors(long runId, GridPosition currentTarget,
                                                       boolean readPosition, boolean readBumpers, boolean readEnergy,
                                                       GridState previousState) throws DbaException {
        requireActiveRun(runId);
        if (!validated) {
            failRun("RESCUE_VALIDATION_REQUIRED");
            throw new DbaException(409, "RUN_NOT_ACTIVE", "Lectura de sensores antes de validar.");
        }
        GridPosition pos = readPosition || previousState == null ? agentPos : previousState.getCurrentPosition();
        GridBumpers bumpers = readBumpers
                ? new GridBumpers(
                        isBlocked(agentPos.neighbor(GridAction.MOVE_NORTH)),
                        isBlocked(agentPos.neighbor(GridAction.MOVE_EAST)),
                        isBlocked(agentPos.neighbor(GridAction.MOVE_SOUTH)),
                        isBlocked(agentPos.neighbor(GridAction.MOVE_WEST)))
                : (previousState != null ? previousState.getBumpers() : null);
        GridEnergy energy = (readEnergy || previousState == null)
                ? (finiteEnergy ? new GridEnergy("FINITE", remainingEnergy) : GridEnergy.unlimited())
                : previousState.getEnergy();
        return new GridState(pos, currentTarget, bumpers, energy, currentControl("N/A"));
    }

    @Override
    public synchronized RunControl principalMove(long runId, GridAction action) throws DbaException {
        requireActiveRun(runId);
        if (!validated) {
            failRun("RESCUE_VALIDATION_REQUIRED");
            throw new DbaException(409, "RUN_NOT_ACTIVE", "Movimiento antes de validar.");
        }
        sleepStepIfNeeded();
        GridPosition next = agentPos.neighbor(action);
        if (isBlocked(next)) {
            failRun("COLLISION");
            return currentControl("APPLIED");
        }
        agentPos = next;
        if (finiteEnergy) {
            remainingEnergy--;
            if (remainingEnergy <= 0) {
                failRun("ENERGY_EXHAUSTED");
                return currentControl("APPLIED");
            }
        }
        return currentControl("APPLIED");
    }

    @Override
    public synchronized RunControl getRunStatus(long runId) {
        return currentControl("N/A");
    }

    @Override
    public synchronized void closeRun(long runId) {
        if (runStatus.isActive() && runId == activeRunId) {
            runStatus = RunStatus.INTERRUPTED;
            reasonCode = "CLOSED_BY_CLIENT";
            logEvent("POST /runs/" + runId + "/close -> INTERRUPTED");
        }
    }

    private boolean isBlocked(GridPosition pos) {
        return pos.getX() < 0 || pos.getX() >= width
                || pos.getY() < 0 || pos.getY() >= height
                || obstacles.contains(pos);
    }

    private void requireActiveRun(long runId) throws DbaException {
        if (runId != activeRunId || !runStatus.isActive()) {
            throw new DbaException(409, "RUN_NOT_ACTIVE", "El run " + runId + " no está activo (" + runStatus + ").");
        }
    }

    private void failRun(String reason) {
        this.runStatus = RunStatus.FAILED;
        this.reasonCode = reason;
    }

    private RunControl currentControl(String actionStatus) {
        int remaining = runStatus == RunStatus.SUCCEEDED ? 0 : 1;
        return new RunControl(activeRunId, runStatus, reasonCode, remaining, actionStatus, actionIdSeq.getAndIncrement());
    }
}
