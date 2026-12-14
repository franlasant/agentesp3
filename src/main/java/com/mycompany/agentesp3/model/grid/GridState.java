package com.mycompany.agentesp3.model.grid;

import com.mycompany.agentesp3.model.RunControl;
import org.json.JSONObject;

/**
 * Estado del buscador en el Grid 2D (sin 'grid.target', ya que los destinos llegan por JADE desde Rudolph).
 */
public class GridState {

    private GridPosition currentPosition;
    private GridPosition targetPosition;
    private GridBumpers bumpers;
    private GridEnergy energy;
    private RunControl control;

    public GridState(GridPosition currentPosition, GridPosition targetPosition,
                     GridBumpers bumpers, GridEnergy energy, RunControl control) {
        this.currentPosition = currentPosition;
        this.targetPosition = targetPosition;
        this.bumpers = bumpers;
        this.energy = energy != null ? energy : GridEnergy.unlimited();
        this.control = control;
    }

    public void updatePosition(JSONObject posJson) {
        this.control = RunControl.fromJson(posJson);
        if (posJson.has("value") && !posJson.isNull("value")) {
            this.currentPosition = GridPosition.fromJson(posJson);
        }
    }

    public void updateBumpers(JSONObject bumpersJson) {
        this.control = RunControl.fromJson(bumpersJson);
        if (bumpersJson.has("value") && !bumpersJson.isNull("value")) {
            this.bumpers = GridBumpers.fromJson(bumpersJson);
        }
    }

    public void updateEnergy(JSONObject energyJson) {
        this.control = RunControl.fromJson(energyJson);
        if (energyJson.has("value") && !energyJson.isNull("value")) {
            this.energy = GridEnergy.fromJson(energyJson);
        }
    }

    public void setTargetPosition(GridPosition targetPosition) {
        this.targetPosition = targetPosition;
    }

    public void updateControl(RunControl control) {
        this.control = control;
    }

    public GridPosition getCurrentPosition() { return currentPosition; }
    public GridPosition getTargetPosition() { return targetPosition; }
    public GridBumpers getBumpers() { return bumpers; }
    public GridEnergy getEnergy() { return energy; }
    public RunControl getControl() { return control; }

    /** Comprueba si la posición actual coincide exactamente con el objetivo asignado por Rudolph. */
    public boolean isAtTarget() {
        return currentPosition != null && targetPosition != null && currentPosition.equals(targetPosition);
    }

    public int getManhattanDistanceToTarget() {
        if (currentPosition == null || targetPosition == null) {
            return Integer.MAX_VALUE;
        }
        return currentPosition.manhattanDistance(targetPosition);
    }
}
