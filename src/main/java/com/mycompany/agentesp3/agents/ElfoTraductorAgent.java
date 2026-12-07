package com.mycompany.agentesp3.agents;

import com.mycompany.agentesp3.protocol.AclLogger;
import com.mycompany.agentesp3.protocol.RescueProtocol;
import jade.core.Agent;
import jade.core.behaviours.Behaviour;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;

/**
 * Agente JADE: Elfo Traductor.
 *
 * Responsabilidad (Pr3.pdf):
 * - Traduce en ambos sentidos entre el habla Generación Z del buscador y el finlandés de Santa:
 *   * "Bro <cuerpo> En Plan" -> "Rakas Joulupukki <cuerpo> Kiitos"
 *   * "Hyvää joulua <cuerpo> Nähdään pian" -> "Bro <cuerpo> En Plan"
 * - Conserva íntegro el cuerpo del mensaje (identificadores, coordenadas y datos de la misión).
 * - Devuelve siempre la traducción al buscador y NO se conecta a DBA Lab.
 */
public class ElfoTraductorAgent extends Agent {

    private MissionContext context;
    private int translationCount = 0;

    @Override
    protected void setup() {
        this.context = MissionContext.getActive();
        System.out.println("[ElfoTraductor] Agente iniciado: " + getLocalName() + " (solo JADE, sin acceso a DBA Lab).");
        updateState("LISTO", "Esperando peticiones de traducción FIPA REQUEST");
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

    private final class TranslationServiceBehaviour extends Behaviour {

        private boolean finished = false;
        private final MessageTemplate template =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_ELF_TRANSLATION);

        @Override
        public void action() {
            ACLMessage msg = myAgent.blockingReceive(template);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            switch (msg.getPerformative()) {
                case ACLMessage.REQUEST -> {
                    String original = msg.getContent();
                    String translated = RescueProtocol.translateElf(original);

                    if (translated != null) {
                        translationCount++;
                        updateState("TRADUCIENDO", "Traducción #" + translationCount);
                        ACLMessage reply = msg.createReply(ACLMessage.INFORM);
                        reply.setContent(translated);
                        AclLogger.logSend(getLocalName(), reply);
                        myAgent.send(reply);
                        updateState("LISTO", "Traducciones completadas: " + translationCount);
                    } else {
                        updateState("ERROR_FORMATO", "Mensaje no reconocido");
                        ACLMessage reply = msg.createReply(ACLMessage.NOT_UNDERSTOOD);
                        reply.setContent("Formato no reconocido para traducción: " + original);
                        AclLogger.logSend(getLocalName(), reply);
                        myAgent.send(reply);
                    }
                }
                case ACLMessage.CANCEL -> {
                    ACLMessage reply = msg.createReply(ACLMessage.INFORM);
                    reply.setContent("Servicio de traducción cerrado.");
                    AclLogger.logSend(getLocalName(), reply);
                    myAgent.send(reply);
                    finished = true;
                    myAgent.doDelete();
                }
                default -> {
                    ACLMessage reply = msg.createReply(ACLMessage.NOT_UNDERSTOOD);
                    reply.setContent("Performativa no esperada por el Elfo Traductor.");
                    AclLogger.logSend(getLocalName(), reply);
                    myAgent.send(reply);
                }
            }
        }

        @Override
        public boolean done() {
            return finished;
        }
    }
}
