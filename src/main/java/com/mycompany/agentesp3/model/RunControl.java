package com.mycompany.agentesp3.model;

import org.json.JSONObject;

/**
 * DTO que encapsula el bloque 'control' y el estado de acción devuelto por DBA Lab.
 */
public class RunControl {

    private final long runId;
    private final RunStatus runStatus;
    private final String reasonCode;
    private final int remainingObjectives;
    private final String actionStatus;
    private final long actionId;

    public RunControl(long runId, RunStatus runStatus, String reasonCode,
                      int remainingObjectives, String actionStatus, long actionId) {
        this.runId = runId;
        this.runStatus = runStatus != null ? runStatus : RunStatus.UNKNOWN;
        this.reasonCode = reasonCode != null ? reasonCode : "NONE";
        this.remainingObjectives = remainingObjectives;
        this.actionStatus = actionStatus != null ? actionStatus : "N/A";
        this.actionId = actionId;
    }

    public RunControl(long runId, RunStatus runStatus, String reasonCode,
                      int remainingObjectives, String actionStatus) {
        this(runId, runStatus, reasonCode, remainingObjectives, actionStatus, -1L);
    }

    public static RunControl fromJson(JSONObject json) {
        JSONObject ctrl = json.has("control") ? json.getJSONObject("control") : json;
        long id = ctrl.optLong("runId", json.optLong("runId", -1L));
        RunStatus status = RunStatus.fromString(ctrl.optString("runStatus", "UNKNOWN"));
        String reason = ctrl.optString("reasonCode", json.optString("reasonCode", "NONE"));
        int remaining = ctrl.optInt("remainingObjectives", 0);
        String actStatus = json.optString("actionStatus", ctrl.optString("actionStatus", "N/A"));
        long actId = json.optLong("actionId", ctrl.optLong("actionId", -1L));
        return new RunControl(id, status, reason, remaining, actStatus, actId);
    }

    public long getRunId() {
        return runId;
    }

    public RunStatus getRunStatus() {
        return runStatus;
    }

    public String getReasonCode() {
        return reasonCode;
    }

    public int getRemainingObjectives() {
        return remainingObjectives;
    }

    public String getActionStatus() {
        return actionStatus;
    }

    public long getActionId() {
        return actionId;
    }

    public boolean isActive() {
        return runStatus.isActive();
    }

    public boolean isTerminal() {
        return runStatus.isTerminal();
    }

    public boolean isSucceeded() {
        return runStatus == RunStatus.SUCCEEDED;
    }

    public boolean isApplied() {
        return "APPLIED".equalsIgnoreCase(actionStatus);
    }

    public boolean isRejected() {
        return "REJECTED".equalsIgnoreCase(actionStatus);
    }

    @Override
    public String toString() {
        return String.format("RunControl[runId=%d, status=%s, reason=%s, action=%s, actionId=%d]",
                runId, runStatus, reasonCode, actionStatus, actionId);
    }
}
