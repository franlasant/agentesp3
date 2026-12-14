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
 * Agente JADE: Santa Claus (rol {@code SANTA} en DBA Lab).
 *
 * <p><b>Flujo completo de conversación ({@link RescueProtocol#CONV_SANTA_MISSION}, protocolo {@code FIPA_CONTRACT_NET}):</b>
 * <ol>
 *   <li><b>Paso 0 ({@code CFP} — único mensaje raíz de la conversación):</b>
 *       Santa inicia {@code conv-santa-mission} creando {@code new ACLMessage(ACLMessage.CFP)}
 *       en formato finlandés <i>De Santa</i> ({@code "Hyvää joulua ... Nähdään pian"}).</li>
 *   <li><b>Paso 1 ({@code PROPOSE} → {@code ACCEPT_PROPOSAL} / {@code REJECT_PROPOSAL}):</b>
 *       Espera el {@code PROPOSE} del Buscador en formato <i>Para Santa</i> ({@code "Rakas Joulupukki ... Kiitos"}).
 *       Abre la partida en DBA Lab ({@code POST /api/v1/runs}) y ejecuta {@code grid.rescue.validate}.
 *       Responde mediante {@code msg.createReply(...)} con {@code ACCEPT_PROPOSAL} (incluyendo {@code runId})
 *       o {@code REJECT_PROPOSAL} (cerrando la misión si falla el sorteo).</li>
 *   <li><b>Paso 2 ({@code INFORM} de entrega → {@code INFORM "HoHoHo!"} / {@code FAILURE}):</b>
 *       Tras rescatar los 8 renos y llegar a la cabaña, el Buscador <b>continúa la misma conversación</b>
 *       respondiendo directamente al {@code ACCEPT_PROPOSAL} con {@code ACLMessage.INFORM}
 *       (Tema 3, diaps. 58 y 61: en Contract Net el participante informa la finalización de la tarea adjudicada).
 *       Santa ejecuta {@code grid.rescue.deliver} y responde vía {@code msg.createReply(...)} con:
 *       <ul>
 *         <li>{@code INFORM} con contenido exacto {@code "HoHoHo!"} (sin prefijo/sufijo, Pr3.pdf §3) si hay éxito.</li>
 *         <li>{@code FAILURE} en finlandés <i>De Santa</i> si la entrega no es válida o hay error técnico.</li>
 *       </ul>
 *       Tras enviar {@code "HoHoHo!"}, la conversación y el agente terminan limpiamente sin esperar ni enviar {@code CANCEL}.</li>
 * </ol>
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

    /**
     * Máquina de estados finita ({@code switch(step)}) que gobierna toda la conversación
     * {@code FIPA_CONTRACT_NET} entre Santa y el Buscador en {@code conv-santa-mission}.
     */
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

        /**
         * PASO 0: Envía la convocatoria inicial {@code CFP} al Buscador.
         * Es el único {@code new ACLMessage(...)} que se crea en la conversación {@code conv-santa-mission};
         * todos los mensajes posteriores entre Santa y Buscador se encadenan con {@code createReply()}.
         */
        private void sendVolunteerCfp() {
            // Breve pausa de cortesía para asegurar que Buscador, Rudolph y Elfo han arrancado sus behaviours
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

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

        /**
         * PASO 1: Recibe la oferta {@code PROPOSE} del Buscador, crea el {@code run} en DBA Lab,
         * ejecuta {@code grid.rescue.validate} y responde con {@code ACCEPT_PROPOSAL} o {@code REJECT_PROPOSAL}.
         */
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

                if (valCtrl.isActive()) {
                    // Réplica ACCEPT_PROPOSAL: conserva conversation-id, protocol, ontology, language e in-reply-to.
                    // Fija replyWith para que la futura entrega (INFORM) de Buscador quede enlazada a este mensaje.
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

        /**
         * PASO 2: Espera en la misma conversación {@code conv-santa-mission} la notificación de entrega
         * del Buscador (un {@code INFORM} replicado al {@code ACCEPT_PROPOSAL}) o un {@code CANCEL}/{@code FAILURE}
         * en caso de aborto en ruta.
         */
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

            // En Contract Net (Tema 3, diaps. 58 y 61), tras ACCEPT_PROPOSAL el participante comunica
            // la finalización de la tarea con INFORM en formato Para Santa (no con un REQUEST nuevo).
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
                updateState("VERIFICANDO_ENTREGA", "Ejecutando grid.rescue.deliver en DBA Lab");
                RunControl deliverCtrl = backend.santaDeliver(activeRunId);
                context.notifyRunUpdated(activeRunId, deliverCtrl);

                if (deliverCtrl.isSucceeded()) {
                    // Réplica final INFORM con "HoHoHo!" SIN prefijo ni sufijo (excepción Pr3.pdf §3).
                    // Según Tema 3 diap. 28, INFORM no exige acuse de recibo: la misión termina limpiamente aquí.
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
