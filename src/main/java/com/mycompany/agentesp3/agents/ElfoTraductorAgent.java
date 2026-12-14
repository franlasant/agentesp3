package com.mycompany.agentesp3.agents;

import com.mycompany.agentesp3.protocol.AclLogger;
import com.mycompany.agentesp3.protocol.RescueProtocol;
import jade.core.Agent;
import jade.core.behaviours.Behaviour;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;

/**
 * Agente JADE: Elfo Traductor (solo JADE, sin acceso a DBA Lab).
 *
 * <p><b>Flujo completo de conversación ({@link RescueProtocol#CONV_ELF_TRANSLATION}):</b>
 * <ol>
 *   <li><b>Apertura única de sesión ({@code REQUEST} → {@code AGREE}):</b>
 *       El Buscador solicita iniciar el servicio de traducción mediante <b>un único {@code REQUEST}</b>
 *       al principio de la misión (Pr3.tutorialComunicacion.pdf §4 y Tema 3, diaps. 26–27).
 *       El Elfo se compromete respondiendo con {@code msg.createReply(ACLMessage.AGREE)}.</li>
 *   <li><b>Consultas de traducción encadenadas ({@code QUERY_REF} → {@code INFORM_REF}):</b>
 *       A partir de ahí, cada traducción se pide encadenando la conversación con {@code QUERY_REF}
 *       (Tema 3, diaps. 39–42 y 68: consultar el valor traducido de una expresión) y el Elfo responde
 *       mediante {@code msg.createReply(ACLMessage.INFORM_REF)} conservando intacto el {@code <cuerpo>}
 *       entre las fórmulas exactas:
 *       <ul>
 *         <li>{@code "Bro <cuerpo> En Plan"} → {@code "Rakas Joulupukki <cuerpo> Kiitos"}</li>
 *         <li>{@code "Hyvää joulua <cuerpo> Nähdään pian"} → {@code "Bro <cuerpo> En Plan"}</li>
 *       </ul>
 *       Si la entrada no cumple el formato exacto, responde {@code NOT_UNDERSTOOD}.</li>
 *   <li><b>Finalización:</b>
 *       <ul>
 *         <li>Si la misión termina bien ({@code "HoHoHo!"}), no se envía {@code CANCEL}.</li>
 *         <li>Si la misión falla o Santa rechaza al candidato, el Buscador envía {@code CANCEL}
 *             y el Elfo cierra su servicio <b>sin devolver ningún mensaje adicional</b> (Tema 3, diap. 50).</li>
 *       </ul>
 *   </li>
 * </ol>
 */
public class ElfoTraductorAgent extends Agent {

    private MissionContext context;
    private int translationCount = 0;

    @Override
    protected void setup() {
        this.context = MissionContext.getActive();
        System.out.println("[ElfoTraductor] Agente iniciado: " + getLocalName() + " (solo JADE, sin acceso a DBA Lab).");
        updateState("LISTO", "Esperando REQUEST inicial de apertura de servicio");
        addBehaviour(new TranslationServiceBehaviour());
    }

    @Override
    protected void takeDown() {
        System.out.println("[ElfoTraductor] Finalizando agente " + getLocalName()
                + " (traducciones realizadas: " + translationCount + ").");
        updateState("FINALIZADO", "Traducciones completadas: " + translationCount);
    }

    private void updateState(String state, String detail) {
        if (context != null) {
            context.notifyAgentState("ELFO", state, detail);
        }
    }

    /**
     * Behaviour del servicio de traducción: gestiona la apertura única ({@code REQUEST -> AGREE}),
     * las consultas encadenadas ({@code QUERY_REF -> INFORM_REF}) y el cierre ante {@code CANCEL}.
     */
    private final class TranslationServiceBehaviour extends Behaviour {

        private boolean finished = false;
        private boolean sessionOpened = false;

        // Aísla el hilo lógico conv-elf-translation para no mezclar mensajes de Santa o Rudolph
        private final MessageTemplate template =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_ELF_TRANSLATION);

        @Override
        public void action() {
            // Recepción bloqueante (Pr3.tutorialComunicacion.pdf §2): espera el siguiente mensaje de la conversación
            ACLMessage msg = myAgent.blockingReceive(template);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            switch (msg.getPerformative()) {
                // 1. ÚNICO REQUEST de la conversación: abre el servicio de traducción y responde AGREE
                case ACLMessage.REQUEST -> handleOpenSessionRequest(msg);

                // 2. CONSULTAS ENCADENADAS (QUERY_REF -> INFORM_REF): traduce sin repetir REQUEST
                case ACLMessage.QUERY_REF -> handleTranslationQuery(msg);

                // 3. CANCEL (exclusivo de aborto/rechazo): cierra en silencio sin devolver mensaje innecesario
                case ACLMessage.CANCEL -> {
                    updateState("CANCELADO", "Servicio cancelado por fallo/rechazo de la misión");
                    finished = true;
                    myAgent.doDelete();
                }

                // 4. Evitar bucles de NOT_UNDERSTOOD (Tema 3, diap. 32)
                case ACLMessage.NOT_UNDERSTOOD ->
                        System.err.println("[ElfoTraductor] Aviso NOT_UNDERSTOOD recibido: " + msg.getContent());

                // 5. Cualquier otra performativa fuera del protocolo se rechaza con NOT_UNDERSTOOD
                default -> {
                    ACLMessage reply = msg.createReply(ACLMessage.NOT_UNDERSTOOD);
                    reply.setContent("Performativa no esperada por el Elfo Traductor.");
                    AclLogger.logSend(getLocalName(), reply);
                    myAgent.send(reply);
                }
            }
        }

        private void handleOpenSessionRequest(ACLMessage msg) {
            if (sessionOpened) {
                // No se debe repetir REQUEST una vez abierta la sesión; debe continuar con QUERY_REF
                ACLMessage reply = msg.createReply(ACLMessage.NOT_UNDERSTOOD);
                reply.setContent("Sesión ya abierta: usa QUERY_REF encadenado para traducir.");
                AclLogger.logSend(getLocalName(), reply);
                myAgent.send(reply);
                return;
            }
            sessionOpened = true;
            updateState("SESION_ABIERTA", "Servicio de traducción aceptado (AGREE)");

            // Réplica AGREE vía createReply(): conserva conversation-id, protocol, ontology e in-reply-to
            ACLMessage agree = msg.createReply(ACLMessage.AGREE);
            agree.setReplyWith("elf-session-ready");
            agree.setContent("Translation service ready.");
            AclLogger.logSend(getLocalName(), agree);
            myAgent.send(agree);
        }

        private void handleTranslationQuery(ACLMessage msg) {
            if (!sessionOpened) {
                ACLMessage reply = msg.createReply(ACLMessage.NOT_UNDERSTOOD);
                reply.setContent("Sesión no iniciada: envía primero un único REQUEST.");
                AclLogger.logSend(getLocalName(), reply);
                myAgent.send(reply);
                return;
            }

            String original = msg.getContent();
            String translated = RescueProtocol.translateElf(original);

            if (translated != null) {
                translationCount++;
                updateState("TRADUCIENDO", "Traducción #" + translationCount);

                // Réplica INFORM_REF vía createReply(): devuelve el texto traducido manteniendo in-reply-to
                ACLMessage reply = msg.createReply(ACLMessage.INFORM_REF);
                reply.setReplyWith("elf-tr-" + translationCount);
                reply.setContent(translated);
                AclLogger.logSend(getLocalName(), reply);
                myAgent.send(reply);
                updateState("LISTO", "Traducciones completadas: " + translationCount);
            } else {
                updateState("ERROR_FORMATO", "Mensaje no reconocido");
                // Si no cumple las fórmulas exactas (p. ej. "HoHoHo!" o falta de tilde), responde NOT_UNDERSTOOD
                ACLMessage reply = msg.createReply(ACLMessage.NOT_UNDERSTOOD);
                reply.setContent("Formato no reconocido para traducción: " + original);
                AclLogger.logSend(getLocalName(), reply);
                myAgent.send(reply);
            }
        }

        @Override
        public boolean done() {
            return finished;
        }
    }
}
