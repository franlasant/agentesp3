package com.mycompany.agentesp3.api;

import com.mycompany.agentesp3.model.RescueChallengeInfo;
import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.RescueRole;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridBumpers;
import com.mycompany.agentesp3.model.grid.GridEnergy;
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

    @Override
    public RunControl startRun() throws DbaException {
        return client.startRun(challengeInfo.getChallengeId());
    }

    @Override
    public RunControl santaValidate(long runId) throws DbaException {
        return client.santaValidate(runId, santaTypeId);
    }

    @Override
    public RunControl santaDeliver(long runId) throws DbaException {
        return client.santaDeliver(runId, santaTypeId);
    }

    @Override
    public RunControl rudolphActivateFirst(long runId) throws DbaException {
        return client.rudolphActivateFirst(runId, rudolphTypeId);
    }

    @Override
    public RunControl rudolphConfirmAndAdvance(long runId, int objectiveId) throws DbaException {
        return client.rudolphConfirmAndAdvance(runId, rudolphTypeId, objectiveId);
    }

    @Override
    public RescueObjective rudolphReadObjective(long runId) throws DbaException {
        return client.rudolphReadObjective(runId, rudolphTypeId);
    }

    @Override
    public GridState principalReadSensors(long runId, GridPosition currentTarget) throws DbaException {
        return client.principalReadSensors(runId, principalTypeId, principalHasEnergy, currentTarget);
    }

    @Override
    public GridState principalReadSensorsSelective(
            long runId, GridPosition currentTarget,
            GridPosition cachedPosition, GridBumpers cachedBumpers, GridEnergy cachedEnergy,
            RunControl fallbackControl,
            boolean readPosition, boolean readBumpers, boolean readEnergy) throws DbaException {
        return client.principalReadSensorsSelective(
                runId, principalTypeId, principalHasEnergy, currentTarget,
                cachedPosition, cachedBumpers, cachedEnergy, fallbackControl,
                readPosition, readBumpers, readEnergy);
    }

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
