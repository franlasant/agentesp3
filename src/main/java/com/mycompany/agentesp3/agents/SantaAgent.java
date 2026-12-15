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

// Agente Santa Claus (rol SANTA): coordina la misión en conv-santa-mission (FIPA_CONTRACT_NET).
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

    // Máquina de estados (step 0 -> 1 -> 2) de la conversación FIPA_CONTRACT_NET con el Buscador.
    private final class SantaMissionBehaviour extends Behaviour {

        private int step = 0;
        private boolean finished = false;
        private long activeRunId = -1L;

        // Única plantilla para toda la conversación Santa <-> Buscador:
        // tanto el reclutamiento inicial como la declaración de entrega comparten conv-santa-mission.
        private final MessageTemplate missionTemplate =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_SANTA_MISSION);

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

        // Paso 0: envía el CFP inicial en finlandés (único mensaje raíz; el resto usa createReply).
        private void sendVolunteerCfp() {
            // Breve pausa de cortesía para asegurar que Buscador, Rudolph y Elfo han arrancado sus behaviours
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            // Montar el CFP con protocolo, conversación, ontología e idioma finlandés De Santa
            ACLMessage cfp = new ACLMessage(ACLMessage.CFP);
            cfp.addReceiver(new AID(context.getBuscadorName(), AID.ISLOCALNAME));
            cfp.setProtocol(RescueProtocol.PROTO_CONTRACT_NET);
            cfp.setConversationId(RescueProtocol.CONV_SANTA_MISSION);
            cfp.setOntology(RescueProtocol.ONTOLOGY_RESCUE);
            cfp.setLanguage(RescueProtocol.LANG_FINNISH_GENZ);
            cfp.setReplyWith("santa-cfp-1");
            cfp.setContent(RescueProtocol.wrapFromSanta("Volunteer needed for reindeer rescue."));

            updateState("CONVOCANDO", "Enviando CFP al buscador en finlandés");
            AclLogger.logSend(getLocalName(), cfp);
            myAgent.send(cfp);
            this.step = 1;
        }

        // Paso 1: recibe PROPOSE, crea el run, valida al voluntario y responde ACCEPT o REJECT.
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

            // FIPA CANCEL (solo si el Buscador abortó antes de recibir propuesta): cerrar sin devolver mensaje
            if (msg.getPerformative() == ACLMessage.CANCEL) {
                updateState("ABORTADO", "El buscador canceló antes de la validación: " + msg.getContent());
                failAndClose("Misión cancelada antes de validación: " + msg.getContent(), null);
                return;
            }

            // Tema 3, diap. 32: evitar bucles si el otro agente envió NOT_UNDERSTOOD
            if (msg.getPerformative() == ACLMessage.NOT_UNDERSTOOD) {
                failAndClose("El buscador indicó NOT_UNDERSTOOD: " + msg.getContent(), null);
                return;
            }

            // En Contract Net se espera PROPOSE en formato finlandés Para Santa; cualquier otro caso -> NOT_UNDERSTOOD
            if (msg.getPerformative() != ACLMessage.PROPOSE || !RescueProtocol.isToSanta(msg.getContent())) {
                ACLMessage reply = msg.createReply(ACLMessage.NOT_UNDERSTOOD);
                reply.setContent(RescueProtocol.wrapFromSanta("Invalid proposal format."));
                AclLogger.logSend(getLocalName(), reply);
                myAgent.send(reply);
                failAndClose("Propuesta inválida recibida por Santa.", null);
                return;
            }

            try {
                // Regla de Pr3.pdf §4: Santa crea el run y valida ANTES de que nadie lea sensores ni se mueva
                updateState("CREANDO_RUN", "POST /api/v1/runs en DBA Lab");
                RunControl startCtrl = backend.startRun();
                this.activeRunId = startCtrl.getRunId();
                context.notifyRunUpdated(activeRunId, startCtrl);

                updateState("VALIDANDO", "Ejecutando grid.rescue.validate (runId=" + activeRunId + ")");
                RunControl valCtrl = backend.santaValidate(activeRunId);
                context.notifyRunUpdated(activeRunId, valCtrl);

                // Enviar ACCEPT_PROPOSAL con el runId y fijar replyWith para enlazar el INFORM final
                if (valCtrl.isActive()) {
                    ACLMessage accept = msg.createReply(ACLMessage.ACCEPT_PROPOSAL);
                    accept.setReplyWith("santa-accept-" + activeRunId);
                    accept.setContent(RescueProtocol.wrapFromSanta("Accepted runId=" + activeRunId + "."));
                    AclLogger.logSend(getLocalName(), accept);
                    myAgent.send(accept);

                    updateState("VALIDADO", "Candidato aceptado (runId=" + activeRunId + "). Esperando entrega (INFORM).");
                    this.step = 2;
                } else {
                    // Réplica REJECT_PROPOSAL: el sorteo rechazó al voluntario; la conversación termina aquí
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

        // Paso 2: espera el INFORM de entrega en la cabaña (o CANCEL/FAILURE si aborta en ruta).
        private void handleDeliveryDeclaration() {
            MessageTemplate tpl = MessageTemplate.or(
                    missionTemplate,
                    MessageTemplate.MatchPerformative(ACLMessage.CANCEL));
            ACLMessage msg = myAgent.blockingReceive(tpl);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            // Solo si la misión falló en ruta llega CANCEL o FAILURE: cerramos el run y terminamos sin responder
            if (msg.getPerformative() == ACLMessage.CANCEL || msg.getPerformative() == ACLMessage.FAILURE) {
                updateState("ABORTADO", "El buscador abortó la misión: " + msg.getContent());
                tryCloseActiveRun();
                finished = true;
                myAgent.doDelete();
                return;
            }

            if (msg.getPerformative() == ACLMessage.NOT_UNDERSTOOD) {
                tryCloseActiveRun();
                failAndClose("El buscador indicó NOT_UNDERSTOOD: " + msg.getContent(), null);
                return;
            }

            // En Contract Net el participante confirma la tarea adjudicada con INFORM en formato Para Santa
            if (msg.getPerformative() != ACLMessage.INFORM || !RescueProtocol.isToSanta(msg.getContent())) {
                ACLMessage reply = msg.createReply(ACLMessage.NOT_UNDERSTOOD);
                reply.setContent(RescueProtocol.wrapFromSanta("Invalid delivery message."));
                AclLogger.logSend(getLocalName(), reply);
                myAgent.send(reply);
                tryCloseActiveRun();
                failAndClose("Mensaje de entrega inválido recibido por Santa.", null);
                return;
            }

            try {
                // Comprobar entrega oficial en DBA Lab y responder "HoHoHo!" puro o FAILURE
                updateState("VERIFICANDO_ENTREGA", "Ejecutando grid.rescue.deliver en DBA Lab");
                RunControl deliverCtrl = backend.santaDeliver(activeRunId);
                context.notifyRunUpdated(activeRunId, deliverCtrl);

                if (deliverCtrl.isSucceeded()) {
                    // "HoHoHo!" se envía sin marco de idioma y cierra la misión sin esperar CANCEL
                    ACLMessage cheer = msg.createReply(ACLMessage.INFORM);
                    cheer.setContent(RescueProtocol.SANTA_FINAL_CHEER);
                    AclLogger.logSend(getLocalName(), cheer);
                    myAgent.send(cheer);
                    updateState("COMPLETADO", "HoHoHo! Entrega verificada (" + deliverCtrl.getReasonCode() + ")");
                } else {
                    // Si DBA Lab rechaza la entrega, respondemos FAILURE en finlandés De Santa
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
