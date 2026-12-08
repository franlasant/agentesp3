package com.mycompany.agentesp3.agents;

import com.mycompany.agentesp3.api.DbaException;
import com.mycompany.agentesp3.api.RescueBackend;
import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridBumpers;
import com.mycompany.agentesp3.model.grid.GridEnergy;
import com.mycompany.agentesp3.model.grid.GridPosition;
import com.mycompany.agentesp3.model.grid.GridState;
import com.mycompany.agentesp3.navigation.MentalMap;
import com.mycompany.agentesp3.navigation.PathPlanner;
import com.mycompany.agentesp3.protocol.AclLogger;
import com.mycompany.agentesp3.protocol.RescueProtocol;
import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.Behaviour;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Agente JADE: Buscador (rol PRINCIPAL en DBA Lab).
 *
 * Responsabilidad (Pr3.pdf):
 * 1. Se ofrece como voluntario ante Santa utilizando siempre al Elfo Traductor para traducir
 *    su habla Generación Z ("Bro <cuerpo> En Plan") al finlandés ("Rakas Joulupukki <cuerpo> Kiitos")
 *    y las respuestas de Santa ("Hyvää joulua <cuerpo> Nähdään pian") a Generación Z.
 * 2. Si Santa lo acepta, recibe el runId y se lo transmite directamente a Rudolph (sin traducción).
 * 3. Navega a los 8 renos conservando su MentalMap entre destinos, avisa a Rudolph al llegar a cada
 *    reno, y tras recibir la posición de la cabaña navega hasta ella.
 * 4. Declara la entrega a Santa (traduciendo vía Elfo) y entiende directamente la despedida final
 *    "HoHoHo!" sin pedir traducción al Elfo.
 */
public class BuscadorAgent extends Agent {

    private MissionContext context;
    private RescueBackend backend;

    private final MentalMap mentalMap = new MentalMap();
    private final PathPlanner planner = new PathPlanner();
    private final List<GridPosition> rescuedPositions = new ArrayList<>();

    private int totalSteps = 0;
    private int elfSeq = 0;

    @Override
    protected void setup() {
        this.context = MissionContext.getActive();
        if (this.context == null) {
            System.err.println("[Buscador] ERROR: No hay MissionContext activo.");
            doDelete();
            return;
        }
        this.backend = context.getBackend();
        System.out.println("[Buscador] Agente iniciado: " + getLocalName() + " (esperando CFP de Santa).");
        updateState("ESPERANDO", "Esperando convocatoria CFP de Santa");
        addBehaviour(new BuscadorMissionBehaviour());
    }

    @Override
    protected void takeDown() {
        System.out.println("[Buscador] Agente " + getLocalName() + " finalizado | Pasos totales=" + totalSteps
                + " | Renos rescatados=" + rescuedPositions.size()
                + " | Llamadas A*=" + planner.getReplanCount()
                + " | Nodos A*=" + planner.getTotalExpandedNodes()
                + " | BFS=" + planner.getBfsComputations());
    }

    private void updateState(String state, String detail) {
        if (context != null) {
            context.notifyAgentState("BUSCADOR", state, detail);
        }
    }

    /**
     * Solicita una traducción al Elfo Traductor mediante FIPA Request y espera la respuesta bloqueante.
     */
    private String translateWithElf(String content) {
        String replyTag = "elf-req-" + (++elfSeq);
        ACLMessage req = new ACLMessage(ACLMessage.REQUEST);
        req.addReceiver(new AID(context.getElfoName(), AID.ISLOCALNAME));
        req.setProtocol(RescueProtocol.PROTO_REQUEST);
        req.setConversationId(RescueProtocol.CONV_ELF_TRANSLATION);
        req.setReplyWith(replyTag);
        req.setContent(content);

        AclLogger.logSend(getLocalName(), req);
        send(req);

        MessageTemplate tpl = MessageTemplate.and(
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_ELF_TRANSLATION),
                MessageTemplate.MatchInReplyTo(replyTag)
        );
        ACLMessage resp = blockingReceive(tpl);
        AclLogger.logReceive(getLocalName(), resp);

        if (resp.getPerformative() != ACLMessage.INFORM) {
            throw new IllegalStateException("El Elfo Traductor no pudo traducir el mensaje: " + resp.getContent());
        }
        return resp.getContent();
    }

    private void notifyCancel(String targetAgentName, String conversationId, String reason) {
        ACLMessage cancel = new ACLMessage(ACLMessage.CANCEL);
        cancel.addReceiver(new AID(targetAgentName, AID.ISLOCALNAME));
        cancel.setConversationId(conversationId);
        cancel.setContent(reason);
        AclLogger.logSend(getLocalName(), cancel);
        send(cancel);
    }

    private void shutdownSupportAgents(boolean includeSanta, String santaConversationId, String reason) {
        notifyCancel(context.getRudolphName(), RescueProtocol.CONV_RUDOLPH_RESCUE, reason);
        notifyCancel(context.getElfoName(), RescueProtocol.CONV_ELF_TRANSLATION, reason);
        if (includeSanta) {
            notifyCancel(context.getSantaName(), santaConversationId, reason);
        }
    }

    private final class BuscadorMissionBehaviour extends Behaviour {

        private int step = 0;
        private boolean finished = false;

        private long runId = -1L;
        private RescueObjective currentObjective;
        private GridState gridState;
        private GridPosition cachedPosition = null;
        private GridEnergy cachedEnergy = null;
        private RunControl lastRunControl = null;
        private boolean sensorResyncNeeded = true;

        private final MessageTemplate santaMissionTpl =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_SANTA_MISSION);
        private final MessageTemplate santaDeliveryTpl =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_SANTA_DELIVERY);
        private final MessageTemplate rudolphTpl =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_RUDOLPH_RESCUE);

        @Override
        public void action() {
            switch (this.step) {
                case 0 -> awaitSantaCfpAndPropose();
                case 1 -> awaitSantaValidationResult();
                case 2 -> requestFirstObjectiveFromRudolph();
                case 3 -> navigateOneStepTowardsObjective();
                case 4 -> confirmReindeerAndGetNextObjective();
                case 5 -> declareDeliveryToSanta();
                default -> {
                    finished = true;
                    myAgent.doDelete();
                }
            }
        }

        private void awaitSantaCfpAndPropose() {
            ACLMessage cfp = myAgent.blockingReceive(santaMissionTpl);
            if (cfp == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), cfp);

            if (cfp.getPerformative() != ACLMessage.CFP) {
                abortMission(true, "Se esperaba CFP de Santa y llegó "
                        + ACLMessage.getPerformative(cfp.getPerformative()));
                return;
            }

            try {
                updateState("TRADUCIENDO_CFP", "Pidiendo al Elfo traducción del mensaje de Santa");
                String cfpGenZ = translateWithElf(cfp.getContent());
                System.out.println("[Buscador] Mensaje de Santa entendido: " + cfpGenZ);

                String volunteerGenZ = RescueProtocol.wrapGenZ("I volunteer.");
                String volunteerFinnish = translateWithElf(volunteerGenZ);

                ACLMessage propose = cfp.createReply(ACLMessage.PROPOSE);
                propose.setContent(volunteerFinnish);
                AclLogger.logSend(getLocalName(), propose);
                myAgent.send(propose);

                updateState("POSTULADO", "Propuesta enviada a Santa. Esperando validación.");
                this.step = 1;
            } catch (Exception e) {
                abortMission(true, "Error traduciendo CFP/PROPOSE: " + e.getMessage());
            }
        }

        private void awaitSantaValidationResult() {
            ACLMessage msg = myAgent.blockingReceive(santaMissionTpl);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            try {
                String translated = translateWithElf(msg.getContent());
                System.out.println("[Buscador] Respuesta de Santa traducida: " + translated);

                if (msg.getPerformative() == ACLMessage.ACCEPT_PROPOSAL) {
                    this.runId = RescueProtocol.extractRunId(translated);
                    if (this.runId <= 0) {
                        abortMission(true, "No se pudo extraer un runId válido de: " + translated);
                        return;
                    }
                    updateState("ACEPTADO", "Misión aceptada (runId=" + runId + "). Contactando con Rudolph.");
                    this.step = 2;
                } else {
                    updateState("RECHAZADO", "Santa rechazó la propuesta: " + translated);
                    shutdownSupportAgents(false, RescueProtocol.CONV_SANTA_MISSION, "Candidato rechazado por Santa");
                    finished = true;
                    myAgent.doDelete();
                }
            } catch (Exception e) {
                abortMission(true, "Error procesando validación de Santa: " + e.getMessage());
            }
        }

        private void requestFirstObjectiveFromRudolph() {
            ACLMessage req = new ACLMessage(ACLMessage.REQUEST);
            req.addReceiver(new AID(context.getRudolphName(), AID.ISLOCALNAME));
            req.setProtocol(RescueProtocol.PROTO_REQUEST);
            req.setConversationId(RescueProtocol.CONV_RUDOLPH_RESCUE);
            req.setReplyWith("rudolph-start-" + System.currentTimeMillis());
            req.setContent(RescueProtocol.encodeStartRudolph(runId));

            updateState("PIDIENDO_DESTINO", "Transmitiendo runId=" + runId + " a Rudolph");
            AclLogger.logSend(getLocalName(), req);
            myAgent.send(req);

            RescueObjective obj = receiveRudolphObjectiveResponse();
            if (obj == null) {
                return;
            }
            setActiveObjective(obj);
            this.step = 3;
        }

        private void navigateOneStepTowardsObjective() {
            try {
                // Lectura selectiva de sensores tras validación favorable de Santa
                boolean needPos = sensorResyncNeeded || cachedPosition == null;
                boolean needEnergy = sensorResyncNeeded || cachedEnergy == null;
                GridBumpers cachedBumpers = (!needPos && cachedPosition != null)
                        ? mentalMap.getCachedBumpers(cachedPosition)
                        : null;
                boolean needBumpers = needPos || cachedBumpers == null;

                this.gridState = backend.principalReadSensorsSelective(
                        runId, currentObjective.getPosition(),
                        cachedPosition, cachedBumpers, cachedEnergy, lastRunControl,
                        needPos, needBumpers, needEnergy);
                if (gridState.getControl() != null) {
                    lastRunControl = gridState.getControl();
                    context.notifyRunUpdated(runId, lastRunControl);
                    if (lastRunControl.isTerminal()) {
                        abortMission(true, "Run terminado al leer sensores: " + lastRunControl);
                        return;
                    }
                }
                cachedPosition = gridState.getCurrentPosition();
                cachedEnergy = gridState.getEnergy();
                sensorResyncNeeded = false;

                // Actualizar mapa mental persistente y GUI
                mentalMap.updateFromPerceptions(gridState.getCurrentPosition(), gridState.getBumpers());
                context.notifyGridStep(mentalMap, gridState.getCurrentPosition(), currentObjective,
                        gridState.getBumpers(), gridState.getEnergy(), totalSteps, planner,
                        new ArrayList<>(rescuedPositions));

                // ¿Hemos llegado ya al objetivo actual? Confirmar posición oficial si fue inferida
                if (gridState.isAtTarget()) {
                    if (!needPos) {
                        GridState confirmed = backend.principalReadSensorsSelective(
                                runId, currentObjective.getPosition(),
                                cachedPosition, gridState.getBumpers(), cachedEnergy, lastRunControl,
                                true, false, false);
                        if (confirmed.getControl() != null) {
                            lastRunControl = confirmed.getControl();
                            context.notifyRunUpdated(runId, lastRunControl);
                            if (lastRunControl.isTerminal()) {
                                abortMission(true, "Run terminado al confirmar posición objetivo: " + lastRunControl);
                                return;
                            }
                        }
                        cachedPosition = confirmed.getCurrentPosition();
                        gridState = confirmed;
                        if (!gridState.isAtTarget()) {
                            sensorResyncNeeded = true;
                            planner.clearPlan();
                            return;
                        }
                    }
                    if (currentObjective.isReindeer()) {
                        updateState("RENO_ALCANZADO", "Alcanzado " + currentObjective + ". Avisando a Rudolph.");
                        this.step = 4;
                    } else if (currentObjective.isCabin()) {
                        updateState("EN_CABANA", "Llegada a la cabaña en " + currentObjective.getPosition() + ". Avisando a Santa.");
                        this.step = 5;
                    }
                    return;
                }

                // Comprobar energía antes de moverse
                if (!gridState.getEnergy().hasEnergy()) {
                    abortMission(true, "Energía agotada antes de alcanzar " + currentObjective);
                    return;
                }

                // Seleccionar acción segura validada contra bumpers físicos
                GridAction nextAction = selectValidatedSafeAction();
                if (nextAction == null) {
                    abortMission(true, "Sin camino seguro disponible hacia " + currentObjective);
                    return;
                }

                RunControl moveCtrl = backend.principalMove(runId, nextAction);
                lastRunControl = moveCtrl;
                context.notifyRunUpdated(runId, moveCtrl);

                if (moveCtrl.isApplied()) {
                    totalSteps++;
                    cachedPosition = gridState.getCurrentPosition().neighbor(nextAction);
                    if (cachedEnergy != null && cachedEnergy.isFinite()) {
                        cachedEnergy = new GridEnergy("FINITE", Math.max(0, cachedEnergy.getRemaining() - 1));
                    }
                } else {
                    System.err.println("[Buscador] Movimiento " + nextAction + " no aplicado ("
                            + moveCtrl.getActionStatus() + ", " + moveCtrl.getReasonCode() + "). Resincronizando.");
                    sensorResyncNeeded = true;
                    planner.clearPlan();
                }

                if (moveCtrl.isTerminal()) {
                    abortMission(true, "Run terminado tras movimiento " + nextAction + ": " + moveCtrl);
                }
            } catch (DbaException e) {
                abortMission(true, "Error DBA Lab durante la navegación: " + e.getMessage());
            }
        }

        private void confirmReindeerAndGetNextObjective() {
            GridPosition pos = gridState.getCurrentPosition();
            ACLMessage req = new ACLMessage(ACLMessage.REQUEST);
            req.addReceiver(new AID(context.getRudolphName(), AID.ISLOCALNAME));
            req.setProtocol(RescueProtocol.PROTO_REQUEST);
            req.setConversationId(RescueProtocol.CONV_RUDOLPH_RESCUE);
            req.setReplyWith("rudolph-confirm-" + currentObjective.getId());
            req.setContent(RescueProtocol.encodeConfirmReindeer(currentObjective.getId(), pos.getX(), pos.getY()));

            updateState("CONFIRMANDO_RENO", "Informando a Rudolph llegada a " + currentObjective);
            AclLogger.logSend(getLocalName(), req);
            myAgent.send(req);

            RescueObjective nextObj = receiveRudolphObjectiveResponse();
            if (nextObj == null) {
                return;
            }
            rescuedPositions.add(currentObjective.getPosition());
            setActiveObjective(nextObj);
            this.step = 3;
        }

        private void declareDeliveryToSanta() {
            try {
                updateState("TRADUCIENDO_ENTREGA", "Traduciendo aviso de llegada a la cabaña vía Elfo");
                String arrivedGenZ = RescueProtocol.wrapGenZ("Arrived at cabin with all reindeer.");
                String arrivedFinnish = translateWithElf(arrivedGenZ);

                ACLMessage req = new ACLMessage(ACLMessage.REQUEST);
                req.addReceiver(new AID(context.getSantaName(), AID.ISLOCALNAME));
                req.setProtocol(RescueProtocol.PROTO_REQUEST);
                req.setConversationId(RescueProtocol.CONV_SANTA_DELIVERY);
                req.setReplyWith("santa-deliver-" + runId);
                req.setContent(arrivedFinnish);

                updateState("DECLARANDO_ENTREGA", "Enviando declaración de entrega a Santa");
                AclLogger.logSend(getLocalName(), req);
                myAgent.send(req);

                ACLMessage reply = myAgent.blockingReceive(santaDeliveryTpl);
                AclLogger.logReceive(getLocalName(), reply);

                if (reply.getPerformative() == ACLMessage.INFORM
                        && RescueProtocol.SANTA_FINAL_CHEER.equals(reply.getContent())) {
                    // Regla explícita de Pr3.pdf: "HoHoHo!" se entiende directamente SIN llamar al Elfo
                    System.out.println("[Buscador] ¡Santa respondió '" + reply.getContent()
                            + "'! Misión de rescate completada (entendido directamente sin traducción).");
                    updateState("COMPLETADO", "HoHoHo! Misión completada en " + totalSteps + " pasos.");
                    shutdownSupportAgents(false, RescueProtocol.CONV_SANTA_DELIVERY, "Misión completada con éxito (HoHoHo!)");
                    RunControl finalCtrl = lastRunControl;
                    if (finalCtrl == null || !finalCtrl.isTerminal()) {
                        try {
                            finalCtrl = backend.getRunStatus(runId);
                        } catch (Exception ignored) {
                        }
                    }
                    context.markMissionFinished(true,
                            "HoHoHo! Misión completada en " + totalSteps + " pasos (" + rescuedPositions.size() + " renos rescatados).",
                            finalCtrl);
                } else {
                    String detail = reply.getContent();
                    if (RescueProtocol.isFromSanta(detail)) {
                        detail = translateWithElf(detail);
                    }
                    updateState("FALLO_ENTREGA", "Santa informó fallo: " + detail);
                    shutdownSupportAgents(false, RescueProtocol.CONV_SANTA_DELIVERY, "Fallo en entrega: " + detail);
                }
            } catch (Exception e) {
                abortMission(true, "Error durante la declaración de entrega: " + e.getMessage());
                return;
            }

            finished = true;
            myAgent.doDelete();
        }

        private RescueObjective receiveRudolphObjectiveResponse() {
            // 1. Esperar AGREE (o FAILURE directo)
            ACLMessage first = myAgent.blockingReceive(rudolphTpl);
            AclLogger.logReceive(getLocalName(), first);

            ACLMessage resultMsg = first;
            if (first.getPerformative() == ACLMessage.AGREE) {
                resultMsg = myAgent.blockingReceive(rudolphTpl);
                AclLogger.logReceive(getLocalName(), resultMsg);
            }

            if (resultMsg.getPerformative() != ACLMessage.INFORM) {
                abortMission(true, "Rudolph no pudo proporcionar objetivo ("
                        + ACLMessage.getPerformative(resultMsg.getPerformative()) + "): " + resultMsg.getContent());
                return null;
            }

            RescueObjective obj = RescueProtocol.decodeObjective(resultMsg.getContent());
            if (obj.isNone()) {
                abortMission(true, "Rudolph devolvió objetivo NONE inesperado.");
                return null;
            }
            return obj;
        }

        private void setActiveObjective(RescueObjective objective) {
            this.currentObjective = objective;
            planner.clearPlan();
            mentalMap.registerTarget(objective.getPosition());
            String label = objective.isCabin()
                    ? "Navegando a CABAÑA " + objective.getPosition()
                    : "Navegando a " + objective + " (rescatados=" + rescuedPositions.size() + ")";
            updateState("NAVEGANDO", label);
        }

        private GridAction selectValidatedSafeAction() {
            for (int attempt = 0; attempt < 4; attempt++) {
                Optional<GridAction> planned = planner.findNextAction(
                        gridState.getCurrentPosition(),
                        gridState.getTargetPosition(),
                        mentalMap
                );
                if (planned.isEmpty()) {
                    return null;
                }
                GridAction candidate = planned.get();
                if (gridState.getBumpers().isSafe(candidate)) {
                    return candidate;
                }
                GridPosition blockedCell = gridState.getCurrentPosition().neighbor(candidate);
                mentalMap.markObstacle(blockedCell);
                planner.clearPlan();
            }
            return null;
        }

        private void abortMission(boolean notifySanta, String reason) {
            System.err.println("[Buscador] Abortando misión: " + reason);
            updateState("ERROR", reason);
            String santaConv = (this.step == 0)
                    ? RescueProtocol.CONV_SANTA_MISSION
                    : RescueProtocol.CONV_SANTA_DELIVERY;
            shutdownSupportAgents(notifySanta, santaConv, reason);
            context.markMissionFinished(false, reason, gridState != null ? gridState.getControl() : null);
            finished = true;
            myAgent.doDelete();
        }

        @Override
        public boolean done() {
            return finished;
        }
    }
}
