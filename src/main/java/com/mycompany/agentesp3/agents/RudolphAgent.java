package com.mycompany.agentesp3.agents;

import com.mycompany.agentesp3.api.DbaException;
import com.mycompany.agentesp3.api.RescueBackend;
import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.protocol.AclLogger;
import com.mycompany.agentesp3.protocol.RescueProtocol;
import jade.core.Agent;
import jade.core.behaviours.Behaviour;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;
import org.json.JSONObject;

/**
 * Agente JADE: Rudolph.
 *
 * Responsabilidad (Pr3.pdf):
 * 1. Recibe del buscador el runId de la partida validada (comunicación directa, sin traducción).
 * 2. Activa el primer destino con 'grid.rescue.next-objective' (kind=FIRST) y lee 'grid.rescue.objective'.
 * 3. Envía al buscador las coordenadas de cada reno siguiendo el protocolo FIPA Request (REQUEST -> AGREE -> INFORM).
 * 4. Cuando el buscador avisa de cada llegada, confirma la recogida (kind=CONFIRM, objectiveId=id),
 *    lee el siguiente objetivo y se lo comunica al buscador hasta facilitar la posición de la cabaña (CABIN).
 */
public class RudolphAgent extends Agent {

    private MissionContext context;
    private RescueBackend backend;

    @Override
    protected void setup() {
        this.context = MissionContext.getActive();
        if (this.context == null) {
            System.err.println("[Rudolph] ERROR: No hay MissionContext activo.");
            doDelete();
            return;
        }
        this.backend = context.getBackend();
        System.out.println("[Rudolph] Agente iniciado: " + getLocalName() + " (esperando runId del buscador).");
        updateState("ESPERANDO", "Esperando START_MISSION con runId del buscador");
        addBehaviour(new RudolphCoordinationBehaviour());
    }

    @Override
    protected void takeDown() {
        System.out.println("[Rudolph] Agente " + getLocalName() + " finalizado.");
    }

    private void updateState(String state, String detail) {
        if (context != null) {
            context.notifyAgentState("RUDOLPH", state, detail);
        }
    }

    private final class RudolphCoordinationBehaviour extends Behaviour {

        private int step = 0;
        private boolean finished = false;
        private long runId = -1L;
        private int confirmedReindeer = 0;

        private final MessageTemplate template =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_RUDOLPH_RESCUE);

        @Override
        public void action() {
            switch (this.step) {
                case 0 -> handleStartMission();
                case 1 -> handleConfirmAndNext();
                case 2 -> handleAwaitShutdown();
                default -> {
                    finished = true;
                    myAgent.doDelete();
                }
            }
        }

        private void handleStartMission() {
            ACLMessage msg = myAgent.blockingReceive(template);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            if (msg.getPerformative() == ACLMessage.CANCEL) {
                updateState("CANCELADO", "Misión cancelada antes de empezar");
                finished = true;
                myAgent.doDelete();
                return;
            }

            if (msg.getPerformative() != ACLMessage.REQUEST) {
                sendNotUnderstood(msg, "Se esperaba REQUEST START_MISSION");
                return;
            }

            try {
                JSONObject payload = new JSONObject(msg.getContent());
                if (!"START_MISSION".equals(payload.optString("action"))) {
                    sendNotUnderstood(msg, "Acción esperada: START_MISSION");
                    return;
                }
                this.runId = payload.getLong("runId");

                // FIPA Request: responder AGREE antes de consultar DBA Lab
                ACLMessage agree = msg.createReply(ACLMessage.AGREE);
                agree.setContent("Activando primer destino en DBA Lab (runId=" + runId + ")");
                AclLogger.logSend(getLocalName(), agree);
                myAgent.send(agree);

                updateState("ACTIVANDO_OBJETIVO", "grid.rescue.next-objective (FIRST)");
                RunControl ctrl = backend.rudolphActivateFirst(runId);
                context.notifyRunUpdated(runId, ctrl);
                if (ctrl.isTerminal()) {
                    sendFailure(msg, "Run terminado al activar primer objetivo: " + ctrl.getReasonCode());
                    finished = true;
                    myAgent.doDelete();
                    return;
                }

                RescueObjective firstObj = backend.rudolphReadObjective(runId);
                context.notifyObjectiveUpdated(firstObj, confirmedReindeer);

                ACLMessage inform = msg.createReply(ACLMessage.INFORM);
                inform.setContent(RescueProtocol.encodeObjective(firstObj));
                AclLogger.logSend(getLocalName(), inform);
                myAgent.send(inform);

                updateState("GUIANDO", "Destino enviado: " + firstObj);
                this.step = firstObj.isCabin() ? 2 : 1;
            } catch (Exception e) {
                sendFailure(msg, "Error al iniciar objetivos en Rudolph: " + e.getMessage());
                updateState("ERROR", e.getMessage());
                finished = true;
                myAgent.doDelete();
            }
        }

        private void handleConfirmAndNext() {
            ACLMessage msg = myAgent.blockingReceive(template);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            if (msg.getPerformative() == ACLMessage.CANCEL) {
                updateState("CANCELADO", "Misión abortada durante el rescate");
                finished = true;
                myAgent.doDelete();
                return;
            }

            if (msg.getPerformative() != ACLMessage.REQUEST) {
                sendNotUnderstood(msg, "Se esperaba REQUEST CONFIRM_REINDEER");
                return;
            }

            try {
                JSONObject payload = new JSONObject(msg.getContent());
                if (!"CONFIRM_REINDEER".equals(payload.optString("action"))) {
                    sendNotUnderstood(msg, "Acción esperada: CONFIRM_REINDEER");
                    return;
                }
                int objectiveId = payload.getInt("objectiveId");

                ACLMessage agree = msg.createReply(ACLMessage.AGREE);
                agree.setContent("Confirmando recogida de reno #" + objectiveId);
                AclLogger.logSend(getLocalName(), agree);
                myAgent.send(agree);

                updateState("CONFIRMANDO", "grid.rescue.next-objective (CONFIRM id=" + objectiveId + ")");
                RunControl ctrl = backend.rudolphConfirmAndAdvance(runId, objectiveId);
                context.notifyRunUpdated(runId, ctrl);
                if (ctrl.isTerminal()) {
                    sendFailure(msg, "Run terminado al confirmar reno #" + objectiveId + ": " + ctrl.getReasonCode());
                    finished = true;
                    myAgent.doDelete();
                    return;
                }

                confirmedReindeer++;
                RescueObjective nextObj = backend.rudolphReadObjective(runId);
                context.notifyObjectiveUpdated(nextObj, confirmedReindeer);

                ACLMessage inform = msg.createReply(ACLMessage.INFORM);
                inform.setContent(RescueProtocol.encodeObjective(nextObj));
                AclLogger.logSend(getLocalName(), inform);
                myAgent.send(inform);

                if (nextObj.isCabin()) {
                    updateState("CABANA_ENVIADA", "8/8 renos confirmados. Cabaña en " + nextObj.getPosition());
                    this.step = 2;
                } else {
                    updateState("GUIANDO", "Renos: " + confirmedReindeer + " | Siguiente: " + nextObj);
                }
            } catch (DbaException e) {
                sendFailure(msg, "Error DBA Lab en Rudolph: " + e.getMessage());
                updateState("ERROR", e.getMessage());
                finished = true;
                myAgent.doDelete();
            } catch (Exception e) {
                sendFailure(msg, "Error procesando confirmación: " + e.getMessage());
                updateState("ERROR", e.getMessage());
                finished = true;
                myAgent.doDelete();
            }
        }

        private void handleAwaitShutdown() {
            ACLMessage msg = myAgent.blockingReceive(template);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);
            String content = msg.getContent() != null ? msg.getContent() : "";
            boolean aborted = msg.getPerformative() == ACLMessage.CANCEL && !content.contains("HoHoHo!");
            if (aborted) {
                updateState("CANCELADO", "Misión abortada tras activar cabaña: " + content);
            } else {
                updateState("FINALIZADO", "Todos los destinos entregados (" + confirmedReindeer + " renos + cabaña)");
            }
            finished = true;
            myAgent.doDelete();
        }

        private void sendNotUnderstood(ACLMessage request, String detail) {
            ACLMessage reply = request.createReply(ACLMessage.NOT_UNDERSTOOD);
            reply.setContent(detail);
            AclLogger.logSend(getLocalName(), reply);
            myAgent.send(reply);
        }

        private void sendFailure(ACLMessage request, String detail) {
            ACLMessage reply = request.createReply(ACLMessage.FAILURE);
            reply.setContent(detail);
            AclLogger.logSend(getLocalName(), reply);
            myAgent.send(reply);
        }

        @Override
        public boolean done() {
            return finished;
        }
    }
}
