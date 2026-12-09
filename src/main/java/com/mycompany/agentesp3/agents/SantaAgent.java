package com.mycompany.agentesp3.agents;

import com.mycompany.agentesp3.api.DbaException;
import com.mycompany.agentesp3.api.RescueBackend;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.protocol.AclLogger;
import com.mycompany.agentesp3.protocol.RescueProtocol;
import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.Behaviour;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;

/**
 * Agente JADE: Santa Claus.
 *
 * Responsabilidad (Pr3.pdf):
 * 1. Busca un voluntario enviando CFP en finlandés ("Hyvää joulua <cuerpo> Nähdään pian").
 * 2. Recibida la propuesta del buscador ("Rakas Joulupukki <cuerpo> Kiitos"), crea el run en DBA Lab
 *    y ejecuta 'grid.rescue.validate'.
 * 3. Comunica el resultado (ACCEPT_PROPOSAL con runId o REJECT_PROPOSAL si falla el sorteo).
 * 4. Cuando el buscador declara la entrega en la cabaña, ejecuta 'grid.rescue.deliver'.
 * 5. Si DBA Lab confirma SUCCEEDED (RESCUE_DELIVERED), responde exactamente "HoHoHo!" sin marco de idioma.
 */
public class SantaAgent extends Agent {

    private MissionContext context;
    private RescueBackend backend;

    @Override
    protected void setup() {
        this.context = MissionContext.getActive();
        if (this.context == null) {
            System.err.println("[Santa] ERROR: No hay MissionContext activo.");
            doDelete();
            return;
        }
        this.backend = context.getBackend();
        System.out.println("[Santa] Agente iniciado: " + getLocalName()
                + " | Reto: " + backend.getChallengeInfo().getName());
        updateState("INICIADO", "Preparando convocatoria de voluntario (CFP)");
        addBehaviour(new SantaMissionBehaviour());
    }

    @Override
    protected void takeDown() {
        System.out.println("[Santa] Agente " + getLocalName() + " finalizado.");
    }

    private void updateState(String state, String detail) {
        if (context != null) {
            context.notifyAgentState("SANTA", state, detail);
        }
    }

    private final class SantaMissionBehaviour extends Behaviour {

        private int step = 0;
        private boolean finished = false;
        private long activeRunId = -1L;

        private final MessageTemplate missionTemplate =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_SANTA_MISSION);
        private final MessageTemplate deliveryTemplate =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_SANTA_DELIVERY);

        @Override
        public void action() {
            switch (this.step) {
                case 0 -> sendVolunteerCfp();
                case 1 -> handleVolunteerProposal();
                case 2 -> handleDeliveryDeclaration();
                default -> {
                    System.err.println("[Santa] Error en protocolo de conversación (estado inválido: " + step + ").");
                    finished = true;
                    myAgent.doDelete();
                }
            }
        }

        private void sendVolunteerCfp() {
            // Breve pausa para garantizar que Buscador, Rudolph y Elfo hayan registrado sus behaviours
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            ACLMessage cfp = new ACLMessage(ACLMessage.CFP);
            cfp.addReceiver(new AID(context.getBuscadorName(), AID.ISLOCALNAME));
            cfp.setProtocol(RescueProtocol.PROTO_CONTRACT_NET);
            cfp.setConversationId(RescueProtocol.CONV_SANTA_MISSION);
            cfp.setReplyWith("santa-cfp-" + System.currentTimeMillis());
            cfp.setContent(RescueProtocol.wrapFromSanta("Volunteer needed for reindeer rescue."));

            updateState("CONVOCANDO", "Enviando CFP al buscador en finlandés");
            AclLogger.logSend(getLocalName(), cfp);
            myAgent.send(cfp);
            this.step = 1;
        }

        private void handleVolunteerProposal() {
            updateState("ESPERANDO_PROPUESTA", "Esperando PROPOSE del buscador");
            MessageTemplate tpl = MessageTemplate.or(
                    missionTemplate,
                    MessageTemplate.MatchPerformative(ACLMessage.CANCEL));
            ACLMessage msg = myAgent.blockingReceive(tpl);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            if (msg.getPerformative() == ACLMessage.CANCEL) {
                updateState("ABORTADO", "El buscador canceló antes de la validación: " + msg.getContent());
                failAndClose("Misión cancelada antes de validación: " + msg.getContent(), null);
                return;
            }

            if (msg.getPerformative() != ACLMessage.PROPOSE || !RescueProtocol.isToSanta(msg.getContent())) {
                ACLMessage reply = msg.createReply(ACLMessage.NOT_UNDERSTOOD);
                reply.setContent(RescueProtocol.wrapFromSanta("Invalid proposal format."));
                AclLogger.logSend(getLocalName(), reply);
                myAgent.send(reply);
                failAndClose("Propuesta inválida recibida por Santa.", null);
                return;
            }

            try {
                updateState("CREANDO_RUN", "POST /api/v1/runs en DBA Lab");
                RunControl startCtrl = backend.startRun();
                this.activeRunId = startCtrl.getRunId();
                context.notifyRunUpdated(activeRunId, startCtrl);

                updateState("VALIDANDO", "Ejecutando grid.rescue.validate (runId=" + activeRunId + ")");
                RunControl valCtrl = backend.santaValidate(activeRunId);
                context.notifyRunUpdated(activeRunId, valCtrl);

                if (valCtrl.isActive()) {
                    ACLMessage accept = msg.createReply(ACLMessage.ACCEPT_PROPOSAL);
                    accept.setContent(RescueProtocol.wrapFromSanta("Accepted runId=" + activeRunId + "."));
                    AclLogger.logSend(getLocalName(), accept);
                    myAgent.send(accept);
                    updateState("VALIDADO", "Candidato aceptado (runId=" + activeRunId + "). Esperando entrega.");
                    this.step = 2;
                } else {
                    ACLMessage reject = msg.createReply(ACLMessage.REJECT_PROPOSAL);
                    reject.setContent(RescueProtocol.wrapFromSanta(
                            "Rejected runId=" + activeRunId + " reason=" + valCtrl.getReasonCode() + "."));
                    AclLogger.logSend(getLocalName(), reject);
                    myAgent.send(reject);
                    updateState("RECHAZADO", "Validación rechazada (" + valCtrl.getReasonCode() + ")");
                    context.markMissionFinished(false,
                            "Candidato rechazado por Santa (" + valCtrl.getReasonCode() + ")", valCtrl);
                    finished = true;
                    myAgent.doDelete();
                }
            } catch (DbaException e) {
                tryCloseActiveRun();
                ACLMessage reject = msg.createReply(ACLMessage.REJECT_PROPOSAL);
                reject.setContent(RescueProtocol.wrapFromSanta("Rejected error=" + e.getErrorCode() + "."));
                AclLogger.logSend(getLocalName(), reject);
                myAgent.send(reject);
                failAndClose("Error de DBA Lab durante la validación: " + e.getMessage(), null);
            }
        }

        private void handleDeliveryDeclaration() {
            ACLMessage msg = myAgent.blockingReceive(deliveryTemplate);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            if (msg.getPerformative() == ACLMessage.CANCEL || msg.getPerformative() == ACLMessage.FAILURE) {
                updateState("ABORTADO", "El buscador abortó la misión: " + msg.getContent());
                tryCloseActiveRun();
                finished = true;
                myAgent.doDelete();
                return;
            }

            if (msg.getPerformative() != ACLMessage.REQUEST || !RescueProtocol.isToSanta(msg.getContent())) {
                ACLMessage reply = msg.createReply(ACLMessage.NOT_UNDERSTOOD);
                reply.setContent(RescueProtocol.wrapFromSanta("Invalid delivery message."));
                AclLogger.logSend(getLocalName(), reply);
                myAgent.send(reply);
                tryCloseActiveRun();
                failAndClose("Mensaje de entrega inválido recibido por Santa.", null);
                return;
            }

            try {
                updateState("VERIFICANDO_ENTREGA", "Ejecutando grid.rescue.deliver en DBA Lab");
                RunControl deliverCtrl = backend.santaDeliver(activeRunId);
                context.notifyRunUpdated(activeRunId, deliverCtrl);

                if (deliverCtrl.isSucceeded()) {
                    ACLMessage cheer = msg.createReply(ACLMessage.INFORM);
                    // Regla explícita de Pr3.pdf: "HoHoHo!" SIN expresiones de inicio ni fin
                    cheer.setContent(RescueProtocol.SANTA_FINAL_CHEER);
                    AclLogger.logSend(getLocalName(), cheer);
                    myAgent.send(cheer);
                    updateState("COMPLETADO", "HoHoHo! Entrega verificada (" + deliverCtrl.getReasonCode() + ")");
                } else {
                    ACLMessage fail = msg.createReply(ACLMessage.FAILURE);
                    fail.setContent(RescueProtocol.wrapFromSanta(
                            "Delivery failed reason=" + deliverCtrl.getReasonCode() + "."));
                    AclLogger.logSend(getLocalName(), fail);
                    myAgent.send(fail);
                    updateState("FALLO_ENTREGA", "Entrega rechazada (" + deliverCtrl.getReasonCode() + ")");
                    context.markMissionFinished(false,
                            "Fallo al verificar entrega: " + deliverCtrl.getReasonCode(), deliverCtrl);
                }
            } catch (DbaException e) {
                ACLMessage fail = msg.createReply(ACLMessage.FAILURE);
                fail.setContent(RescueProtocol.wrapFromSanta("Delivery error=" + e.getErrorCode() + "."));
                AclLogger.logSend(getLocalName(), fail);
                myAgent.send(fail);
                failAndClose("Error de DBA Lab en grid.rescue.deliver: " + e.getMessage(), null);
                return;
            }

            finished = true;
            myAgent.doDelete();
        }

        private void tryCloseActiveRun() {
            if (activeRunId > 0) {
                try {
                    RunControl st = backend.getRunStatus(activeRunId);
                    if (st != null && st.isActive()) {
                        backend.closeRun(activeRunId);
                    }
                } catch (Exception ignored) {
                }
            }
        }

        private void failAndClose(String reason, RunControl ctrl) {
            updateState("ERROR", reason);
            context.markMissionFinished(false, reason, ctrl);
            finished = true;
            myAgent.doDelete();
        }

        @Override
        public boolean done() {
            return finished;
        }
    }
}
