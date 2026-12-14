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
 * Agente JADE: Rudolph (rol {@code RUDOLPH} en DBA Lab).
 *
 * <p><b>Flujo completo de conversación ({@link RescueProtocol#CONV_RUDOLPH_RESCUE}, protocolo {@code FIPA_QUERY}):</b>
 * <ol>
 *   <li><b>Paso 0 ({@code QUERY_REF START_MISSION} → {@code INFORM_REF} Reno #1):</b>
 *       El Buscador envía un único mensaje raíz {@code QUERY_REF} en JSON con el {@code runId}
 *       validado por Santa (sin fórmulas ni Elfo, excepción de Pr3.pdf §3).
 *       Rudolph activa el primer destino ({@code grid.rescue.next-objective}, {@code kind=FIRST}),
 *       lee sus coordenadas ({@code grid.rescue.objective}) y responde directamente con
 *       {@code msg.createReply(ACLMessage.INFORM_REF)} (Tema 3, diaps. 39–42: consulta de valor sin {@code AGREE} previos).</li>
 *   <li><b>Paso 1 ({@code QUERY_REF CONFIRM_REINDEER} → {@code INFORM_REF} siguiente objetivo):</b>
 *       Para cada uno de los 8 renos alcanzados, el Buscador encadena la conversación mediante
 *       {@code createReply(ACLMessage.QUERY_REF)} con {@code CONFIRM_REINDEER}. Rudolph confirma la recogida
 *       ({@code kind=CONFIRM}), consulta el siguiente objetivo y responde vía {@code createReply(ACLMessage.INFORM_REF)}.</li>
 *   <li><b>Finalización autónoma al entregar la cabaña ({@code CABIN}):</b>
 *       Cuando confirma el octavo reno y envía el {@code INFORM_REF} con las coordenadas de la cabaña,
 *       la responsabilidad de Rudolph ha concluido por completo y finaliza autónomamente ({@code doDelete()})
 *       <b>sin esperar ningún {@code CANCEL}</b>. {@code CANCEL} solo se recibe si la misión aborta antes.</li>
 * </ol>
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

    /**
     * Máquina de estados ({@code step 0 -> step 1}) que atiende las consultas {@code FIPA_QUERY}
     * del Buscador en {@code conv-rudolph-rescue} hasta entregar la posición de la cabaña.
     */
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

        /**
         * PASO 0: Recibe {@code QUERY_REF START_MISSION(runId)}, activa el primer objetivo en DBA Lab
         * y responde con {@code INFORM_REF} que contiene el JSON del primer reno.
         */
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

        /**
         * PASO 1 (bucle de los 8 renos): Recibe {@code QUERY_REF CONFIRM_REINDEER}, confirma en DBA Lab,
         * lee el siguiente destino y lo devuelve con {@code INFORM_REF}. Al entregar {@code CABIN}, finaliza solo.
         */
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
