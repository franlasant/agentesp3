package com.mycompany.agentesp3.api;

import com.mycompany.agentesp3.model.RescueChallengeInfo;
import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridPosition;
import com.mycompany.agentesp3.model.grid.GridState;
import java.util.function.Consumer;

// Interfaz común entre el servidor DBA Lab real y el simulador local offline.
public interface RescueBackend {

    RescueChallengeInfo getChallengeInfo();

    void setEventListener(Consumer<String> listener);

    // Operaciones de SANTA
    RunControl startRun() throws DbaException;
    RunControl santaValidate(long runId) throws DbaException;
    RunControl santaDeliver(long runId) throws DbaException;

    // Operaciones de RUDOLPH
    RunControl rudolphActivateFirst(long runId) throws DbaException;
    RunControl rudolphConfirmAndAdvance(long runId, int objectiveId) throws DbaException;
    RescueObjective rudolphReadObjective(long runId) throws DbaException;

    // Operaciones de PRINCIPAL (Buscador)
    default GridState principalReadSensors(long runId, GridPosition currentTarget) throws DbaException {
        return principalReadSensors(runId, currentTarget, true, true, true, null);
    }

    GridState principalReadSensors(long runId, GridPosition currentTarget,
                                   boolean readPosition, boolean readBumpers, boolean readEnergy,
                                   GridState previousState) throws DbaException;

    RunControl principalMove(long runId, GridAction action) throws DbaException;

    // Control del run
    RunControl getRunStatus(long runId) throws DbaException;
    void closeRun(long runId) throws DbaException;

    // Hooks opcionales de visualización y ritmo (simulador local)
    default int getKnownWorldWidth() { return -1; }
    default int getKnownWorldHeight() { return -1; }
    default long getStepDelayMs() { return -1L; }
    default void setStepDelayMs(long delayMs) {}
}
