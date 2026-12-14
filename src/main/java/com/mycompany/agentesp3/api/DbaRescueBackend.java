package com.mycompany.agentesp3.api;

import com.mycompany.agentesp3.model.RescueChallengeInfo;
import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.RescueRole;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridPosition;
import com.mycompany.agentesp3.model.grid.GridState;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Implementación real de RescueBackend conectada al servidor DBA Lab mediante DbaClient.
 */
public class DbaRescueBackend implements RescueBackend {

    private final DbaClient client;
    private final RescueChallengeInfo challengeInfo;
    private final long santaTypeId;
    private final long rudolphTypeId;
    private final long principalTypeId;
    private final boolean principalHasEnergy;

    /**
     * Resuelve los {@code agentTypeId} oficiales de cada rol ({@code SANTA}, {@code RUDOLPH}, {@code PRINCIPAL})
     * y detecta si el reto dispone del sensor opcional {@code grid.energy}.
     */
    public DbaRescueBackend(DbaClient client, RescueChallengeInfo challengeInfo) {
        this.client = Objects.requireNonNull(client, "DbaClient no puede ser nulo");
        this.challengeInfo = Objects.requireNonNull(challengeInfo, "RescueChallengeInfo no puede ser nulo");
        this.santaTypeId = challengeInfo.getAgentTypeId(RescueRole.SANTA);
        this.rudolphTypeId = challengeInfo.getAgentTypeId(RescueRole.RUDOLPH);
        this.principalTypeId = challengeInfo.getAgentTypeId(RescueRole.PRINCIPAL);
        this.principalHasEnergy = challengeInfo.getParticipant(RescueRole.PRINCIPAL).hasSensor("grid.energy");
    }

    @Override
    public RescueChallengeInfo getChallengeInfo() {
        return challengeInfo;
    }

    @Override
    public void setEventListener(Consumer<String> listener) {
        client.setEventListener(listener);
    }

    /** Rol SANTA: crea una nueva partida ({@code POST /api/v1/runs}). */
    @Override
    public RunControl startRun() throws DbaException {
        return client.startRun(challengeInfo.getChallengeId());
    }

    /** Rol SANTA: ejecuta {@code grid.rescue.validate} para el sorteo de candidato. */
    @Override
    public RunControl santaValidate(long runId) throws DbaException {
        return client.santaValidate(runId, santaTypeId);
    }

    /** Rol SANTA: ejecuta {@code grid.rescue.deliver} para verificar la llegada final a la cabaña. */
    @Override
    public RunControl santaDeliver(long runId) throws DbaException {
        return client.santaDeliver(runId, santaTypeId);
    }

    /** Rol RUDOLPH: activa el primer objetivo ({@code grid.rescue.next-objective}, {@code kind=FIRST}). */
    @Override
    public RunControl rudolphActivateFirst(long runId) throws DbaException {
        return client.rudolphActivateFirst(runId, rudolphTypeId);
    }

    /** Rol RUDOLPH: confirma la recogida de un reno ({@code kind=CONFIRM}) y habilita el siguiente destino. */
    @Override
    public RunControl rudolphConfirmAndAdvance(long runId, int objectiveId) throws DbaException {
        return client.rudolphConfirmAndAdvance(runId, rudolphTypeId, objectiveId);
    }

    /** Rol RUDOLPH: consulta el destino activo actual ({@code grid.rescue.objective}). */
    @Override
    public RescueObjective rudolphReadObjective(long runId) throws DbaException {
        return client.rudolphReadObjective(runId, rudolphTypeId);
    }

    /** Rol PRINCIPAL (Buscador): lee selectivamente {@code grid.position}, {@code grid.bumpers} y {@code grid.energy}. */
    @Override
    public GridState principalReadSensors(long runId, GridPosition currentTarget,
                                          boolean readPosition, boolean readBumpers, boolean readEnergy,
                                          GridState previousState) throws DbaException {
        return client.principalReadSensors(runId, principalTypeId, principalHasEnergy,
                currentTarget, readPosition, readBumpers, readEnergy, previousState);
    }

    /** Rol PRINCIPAL (Buscador): ejecuta una acción de desplazamiento cardinal ({@code grid.move.*}). */
    @Override
    public RunControl principalMove(long runId, GridAction action) throws DbaException {
        return client.principalMove(runId, principalTypeId, action);
    }

    @Override
    public RunControl getRunStatus(long runId) throws DbaException {
        return client.getRunStatus(runId);
    }

    @Override
    public void closeRun(long runId) throws DbaException {
        client.closeRun(runId);
    }
}
