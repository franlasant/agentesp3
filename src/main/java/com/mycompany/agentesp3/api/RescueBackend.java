package com.mycompany.agentesp3.api;

import com.mycompany.agentesp3.model.RescueChallengeInfo;
import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridBumpers;
import com.mycompany.agentesp3.model.grid.GridEnergy;
import com.mycompany.agentesp3.model.grid.GridPosition;
import com.mycompany.agentesp3.model.grid.GridState;
import java.util.function.Consumer;

/**
 * Interfaz común para el entorno de rescate (producción DBA Lab o simulador local offline).
 * Permite ejecutar los 4 agentes JADE reales tanto contra el servidor orca.ugr.es como en modo
 * simulación/test sin modificar el protocolo de comunicación ni la navegación.
 */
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
    GridState principalReadSensors(long runId, GridPosition currentTarget) throws DbaException;

    default GridState principalReadSensorsSelective(
            long runId, GridPosition currentTarget,
            GridPosition cachedPosition, GridBumpers cachedBumpers, GridEnergy cachedEnergy,
            RunControl fallbackControl,
            boolean readPosition, boolean readBumpers, boolean readEnergy) throws DbaException {
        return principalReadSensors(runId, currentTarget);
    }

    RunControl principalMove(long runId, GridAction action) throws DbaException;

    // Control del run
    RunControl getRunStatus(long runId) throws DbaException;
    void closeRun(long runId) throws DbaException;
}
