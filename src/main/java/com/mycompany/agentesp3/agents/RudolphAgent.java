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

// Agente Rudolph (rol RUDOLPH): entrega por FIPA_QUERY (JSON sin Elfo) los 8 renos y la cabaña.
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
        System.out.println("[Rudolph] Agente iniciado: " + getLocalName() + " (esperando QUERY_REF START_MISSION).");
        updateState("ESPERANDO", "Esperando QUERY_REF con runId del buscador");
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

    // Atiende consultas FIPA_QUERY del Buscador (step 0 inicio, step 1 confirmaciones).
    private final class RudolphCoordinationBehaviour extends Behaviour {

        private int step = 0;
        private boolean finished = false;
        private long runId = -1L;
        private int confirmedReindeer = 0;

        // Aísla la conversación conv-rudolph-rescue (FIPA_QUERY) Buscador <-> Rudolph
        private final MessageTemplate template =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_RUDOLPH_RESCUE);

        @Override
        public void action() {
            switch (this.step) {
                case 0 -> handleStartMissionQuery();
                case 1 -> handleConfirmAndNextQuery();
                default -> {
                    finished = true;
                    myAgent.doDelete();
                }
            }
        }

        // Paso 0: recibe QUERY_REF START_MISSION(runId), activa FIRST en DBA Lab y devuelve el reno #1.
        private void handleStartMissionQuery() {
            ACLMessage msg = myAgent.blockingReceive(template);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            // CANCEL solo ocurre si Santa rechazó al candidato o hubo aborto previo: cerrar sin responder
            if (msg.getPerformative() == ACLMessage.CANCEL) {
                updateState("CANCELADO", "Misión cancelada antes de empezar");
                finished = true;
                myAgent.doDelete();
                return;
            }

            if (msg.getPerformative() == ACLMessage.NOT_UNDERSTOOD) {
                updateState("ERROR", "Recibido NOT_UNDERSTOOD: " + msg.getContent());
                finished = true;
                myAgent.doDelete();
                return;
            }

            // Protocolo FIPA_QUERY (Tema 3, diaps. 39-42): se espera QUERY_REF con acción START_MISSION
            if (msg.getPerformative() != ACLMessage.QUERY_REF) {
                sendNotUnderstood(msg, "Se esperaba QUERY_REF START_MISSION");
                return;
            }

            try {
                JSONObject payload = new JSONObject(msg.getContent());
                if (!"START_MISSION".equals(payload.optString("action"))) {
                    sendNotUnderstood(msg, "Acción esperada: START_MISSION");
                    return;
                }
                // Extraer el runId validado por Santa y activar el primer destino en DBA Lab
                this.runId = payload.getLong("runId");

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

                // Réplica directa INFORM_REF vía createReply() (sin AGREE intermedio innecesario)
                ACLMessage informRef = msg.createReply(ACLMessage.INFORM_REF);
                informRef.setReplyWith(firstObj.isCabin() ? "rudolph-cabin" : "rudolph-obj-" + firstObj.getId());
                informRef.setContent(RescueProtocol.encodeObjective(firstObj));
                AclLogger.logSend(getLocalName(), informRef);
                myAgent.send(informRef);

                if (firstObj.isCabin()) {
                    updateState("FINALIZADO", "Cabaña entregada directamente en " + firstObj.getPosition());
                    finished = true;
                    myAgent.doDelete();
                } else {
                    updateState("GUIANDO", "Destino enviado: " + firstObj);
                    this.step = 1;
                }
            } catch (Exception e) {
                sendFailure(msg, "Error al iniciar objetivos en Rudolph: " + e.getMessage());
                updateState("ERROR", e.getMessage());
                finished = true;
                myAgent.doDelete();
            }
        }

        // Paso 1: confirma cada reno (CONFIRM) y devuelve el siguiente objetivo hasta entregar CABIN.
        private void handleConfirmAndNextQuery() {
            ACLMessage msg = myAgent.blockingReceive(template);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            // CANCEL solo llega si el Buscador se queda sin energía o falla en ruta: cerrar en silencio
            if (msg.getPerformative() == ACLMessage.CANCEL) {
                updateState("CANCELADO", "Misión abortada durante el rescate");
                finished = true;
                myAgent.doDelete();
                return;
            }

            if (msg.getPerformative() == ACLMessage.NOT_UNDERSTOOD) {
                updateState("ERROR", "Recibido NOT_UNDERSTOOD: " + msg.getContent());
                finished = true;
                myAgent.doDelete();
                return;
            }

            if (msg.getPerformative() != ACLMessage.QUERY_REF) {
                sendNotUnderstood(msg, "Se esperaba QUERY_REF CONFIRM_REINDEER");
                return;
            }

            try {
                JSONObject payload = new JSONObject(msg.getContent());
                if (!"CONFIRM_REINDEER".equals(payload.optString("action"))) {
                    sendNotUnderstood(msg, "Acción esperada: CONFIRM_REINDEER");
                    return;
                }
                // Confirmar recogida del reno en DBA Lab y leer el siguiente objetivo
                int objectiveId = payload.getInt("objectiveId");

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

                // Réplica INFORM_REF encadenada con el siguiente reno o con la cabaña final (CABIN)
                ACLMessage informRef = msg.createReply(ACLMessage.INFORM_REF);
                informRef.setReplyWith(nextObj.isCabin() ? "rudolph-cabin" : "rudolph-obj-" + nextObj.getId());
                informRef.setContent(RescueProtocol.encodeObjective(nextObj));
                AclLogger.logSend(getLocalName(), informRef);
                myAgent.send(informRef);

                if (nextObj.isCabin()) {
                    // Al entregar la cabaña, Rudolph completa su trabajo y cierra limpiamente sin esperar CANCEL
                    updateState("FINALIZADO",
                            "8/8 renos confirmados y cabaña entregada en " + nextObj.getPosition());
                    finished = true;
                    myAgent.doDelete();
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
