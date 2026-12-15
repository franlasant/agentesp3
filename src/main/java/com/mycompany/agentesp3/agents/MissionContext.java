package com.mycompany.agentesp3.agents;

import com.mycompany.agentesp3.api.RescueBackend;
import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.model.grid.GridBumpers;
import com.mycompany.agentesp3.model.grid.GridEnergy;
import com.mycompany.agentesp3.model.grid.GridPosition;
import com.mycompany.agentesp3.navigation.MentalMap;
import com.mycompany.agentesp3.navigation.PathPlanner;
import com.mycompany.agentesp3.protocol.RescueProtocol;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

// Contexto compartido solo para arranque, observabilidad en GUI y control de pausa/velocidad
// (los datos reales de la misión viajan siempre por mensajes FIPA ACL).
public final class MissionContext {

    /** Interfaz de observadores pasivos (GUI Swing y tests de integración). */
    public interface Observer {
        default void onAgentState(String agentRole, String state, String detail) {}
        default void onRunUpdated(long runId, RunControl control) {}
        default void onObjectiveUpdated(RescueObjective objective, int rescuedCount) {}
        default void onGridStep(MentalMap mentalMap, GridPosition current, RescueObjective target,
                                GridBumpers bumpers, GridEnergy energy, int steps,
                                PathPlanner planner, List<GridPosition> rescuedPositions) {}
        default void onMissionFinished(boolean success, String summary, RunControl finalControl) {}
    }

    private static volatile MissionContext activeInstance;

    private final RescueBackend backend;
    private final String santaName;
    private final String buscadorName;
    private final String rudolphName;
    private final String elfoName;
    private volatile Observer observer;

    private final CountDownLatch completionLatch = new CountDownLatch(1);
    private final AtomicReference<Boolean> missionSucceeded = new AtomicReference<>(null);
    private final AtomicReference<String> finalSummary = new AtomicReference<>("");
    private final AtomicReference<RunControl> finalControl = new AtomicReference<>(null);
    private volatile int totalSteps = 0;
    private volatile int totalRescued = 0;

    // Controles interactivos de visualización (Pausa / +1 Paso / Velocidad en vivo)
    private final Object pauseLock = new Object();
    private volatile boolean paused = false;
    private volatile boolean stepOnce = false;
    private volatile long uiStepDelayMs = -1L;

    public MissionContext(RescueBackend backend, String santaName, String buscadorName,
                          String rudolphName, String elfoName) {
        this.backend = Objects.requireNonNull(backend, "RescueBackend no puede ser nulo");
        this.santaName = santaName != null ? santaName : RescueProtocol.AGENT_SANTA;
        this.buscadorName = buscadorName != null ? buscadorName : RescueProtocol.AGENT_BUSCADOR;
        this.rudolphName = rudolphName != null ? rudolphName : RescueProtocol.AGENT_RUDOLPH;
        this.elfoName = elfoName != null ? elfoName : RescueProtocol.AGENT_ELFO;
    }

    public static MissionContext createDefault(RescueBackend backend, String suffix) {
        String s = (suffix == null || suffix.isBlank()) ? "" : ("_" + suffix.trim());
        MissionContext ctx = new MissionContext(
                backend,
                RescueProtocol.AGENT_SANTA + s,
                RescueProtocol.AGENT_BUSCADOR + s,
                RescueProtocol.AGENT_RUDOLPH + s,
                RescueProtocol.AGENT_ELFO + s
        );
        activeInstance = ctx;
        return ctx;
    }

    public static MissionContext getActive() {
        return activeInstance;
    }

    public static void setActive(MissionContext ctx) {
        activeInstance = ctx;
    }

    public RescueBackend getBackend() { return backend; }
    public String getSantaName() { return santaName; }
    public String getBuscadorName() { return buscadorName; }
    public String getRudolphName() { return rudolphName; }
    public String getElfoName() { return elfoName; }

    // =========================================================================
    // NOTIFICACIÓN A OBSERVADORES Y FINALIZACIÓN DE MISIÓN
    // =========================================================================

    public void setObserver(Observer observer) {
        this.observer = observer;
    }

    public void notifyAgentState(String agentRole, String state, String detail) {
        Observer obs = this.observer;
        if (obs != null) {
            obs.onAgentState(agentRole, state, detail);
        }
    }

    public void notifyRunUpdated(long runId, RunControl control) {
        Observer obs = this.observer;
        if (obs != null) {
            obs.onRunUpdated(runId, control);
        }
    }

    public void notifyObjectiveUpdated(RescueObjective objective, int rescuedCount) {
        this.totalRescued = rescuedCount;
        Observer obs = this.observer;
        if (obs != null) {
            obs.onObjectiveUpdated(objective, rescuedCount);
        }
    }

    public void notifyGridStep(MentalMap mentalMap, GridPosition current, RescueObjective target,
                               GridBumpers bumpers, GridEnergy energy, int steps,
                               PathPlanner planner, List<GridPosition> rescuedPositions) {
        this.totalSteps = steps;
        Observer obs = this.observer;
        if (obs != null) {
            obs.onGridStep(mentalMap, current, target, bumpers, energy, steps, planner, rescuedPositions);
        }
    }

    // Registra el resultado final, desbloquea la pausa de la GUI y libera awaitCompletion.
    public void markMissionFinished(boolean success, String summary, RunControl control) {
        if (missionSucceeded.compareAndSet(null, success)) {
            finalSummary.set(summary != null ? summary : "");
            finalControl.set(control);
            synchronized (pauseLock) {
                paused = false;
                pauseLock.notifyAll();
            }
            Observer obs = this.observer;
            if (obs != null) {
                obs.onMissionFinished(success, summary, control);
            }
            completionLatch.countDown();
        }
    }

    // =========================================================================
    // CONTROLES EN VIVO DE LA GUI (PAUSA, +1 PASO Y RETARDO ENTRE PASOS)
    // =========================================================================

    public boolean isPaused() {
        return paused;
    }

    public void setPaused(boolean pause) {
        synchronized (pauseLock) {
            this.paused = pause;
            if (!pause) {
                this.stepOnce = false;
            }
            pauseLock.notifyAll();
        }
    }

    public void requestSingleStep() {
        synchronized (pauseLock) {
            this.paused = true;
            this.stepOnce = true;
            pauseLock.notifyAll();
        }
    }

    public long getUiStepDelayMs() {
        return uiStepDelayMs;
    }

    public void setUiStepDelayMs(long delayMs) {
        this.uiStepDelayMs = delayMs;
        if (delayMs >= 0) {
            backend.setStepDelayMs(0L);
        }
    }

    // Aplica la pausa interactiva, el avance paso a paso (+1) y el retardo del slider de la GUI.
    public void applyUiPacing() {
        // Si está pausado, esperar hasta reanudar o recibir un paso único (+1)
        if (paused) {
            synchronized (pauseLock) {
                while (paused && !stepOnce && missionSucceeded.get() == null) {
                    try {
                        pauseLock.wait(100L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (stepOnce) {
                    stepOnce = false;
                }
            }
        }
        // Aplicar retardo visual del slider cuando la ejecución está activa
        long d = uiStepDelayMs;
        if (d > 0 && !paused) {
            try {
                Thread.sleep(d);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public boolean awaitCompletion(long timeout, TimeUnit unit) throws InterruptedException {
        return completionLatch.await(timeout, unit);
    }

    public Boolean getMissionSucceeded() { return missionSucceeded.get(); }
    public String getFinalSummary() { return finalSummary.get(); }
    public RunControl getFinalControl() { return finalControl.get(); }
    public int getTotalSteps() { return totalSteps; }
    public int getTotalRescued() { return totalRescued; }
}
