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
        // Buscador -> Elfo (FIPA_REQUEST, conv-elf-translation): reply-with único ("elf-req-N")
        // para correlacionar exactamente esta petición y evitar mezclarla con otras conversaciones.
        String replyTag = "elf-req-" + (++elfSeq);
        ACLMessage req = new ACLMessage(ACLMessage.REQUEST);
        req.addReceiver(new AID(context.getElfoName(), AID.ISLOCALNAME));
        req.setProtocol(RescueProtocol.PROTO_REQUEST);
        req.setConversationId(RescueProtocol.CONV_ELF_TRANSLATION);
        req.setReplyWith(replyTag);
        req.setContent(content);

        AclLogger.logSend(getLocalName(), req);
        send(req);

        // Filtra por ConversationId + in-reply-to (Pr3.tutorialComunicacion.pdf §1): sincroniza
        // el retorno exacto del Elfo (INFORM con la traducción o NOT_UNDERSTOOD si falló el formato).
        MessageTemplate tpl = MessageTemplate.and(
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_ELF_TRANSLATION),
                MessageTemplate.MatchInReplyTo(replyTag)
        );
        ACLMessage resp = blockingReceive(tpl);
        if (resp == null) {
            throw new IllegalStateException("Interrupción esperando traducción del Elfo Traductor.");
        }
        AclLogger.logReceive(getLocalName(), resp);

        if (resp.getPerformative() != ACLMessage.INFORM) {
            throw new IllegalStateException("El Elfo Traductor no pudo traducir el mensaje: " + resp.getContent());
        }
        return resp.getContent();
    }

    // FIPA CANCEL: comunica a otro agente que la acción/servicio queda cancelado para cierre o aborto limpio.
    private void notifyCancel(String targetAgentName, String conversationId, String reason) {
        ACLMessage cancel = new ACLMessage(ACLMessage.CANCEL);
        cancel.addReceiver(new AID(targetAgentName, AID.ISLOCALNAME));
        cancel.setConversationId(conversationId);
        cancel.setContent(reason);
        AclLogger.logSend(getLocalName(), cancel);
        send(cancel);
    }

    private void shutdownSupportAgents(boolean includeSanta, long currentRunId, String reason) {
        notifyCancel(context.getRudolphName(), RescueProtocol.CONV_RUDOLPH_RESCUE, reason);
        notifyCancel(context.getElfoName(), RescueProtocol.CONV_ELF_TRANSLATION, reason);
        if (includeSanta) {
            String santaConv = currentRunId > 0
                    ? RescueProtocol.CONV_SANTA_DELIVERY
                    : RescueProtocol.CONV_SANTA_MISSION;
            notifyCancel(context.getSantaName(), santaConv, reason);
        }
    }

    private final class BuscadorMissionBehaviour extends Behaviour {

        private int step = 0;
        private boolean finished = false;

        private long runId = -1L;
        private RescueObjective currentObjective;
        private GridState gridState;
        private GridPosition localPos;
        private GridEnergy localEnergy;
        private RunControl lastMoveControl;
        private boolean forceFullSensorSync = true;

        // Plantillas por ConversationId: garantizan no mezclar respuestas de Santa y Rudolph.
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
            // Paso 0 (FIPA_CONTRACT_NET, conv-santa-mission): espera bloqueante del CFP de Santa.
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
                // Regla de Pr3.pdf §3: antes de interpretar a Santa y antes de escribirle, traduce vía Elfo.
                updateState("TRADUCIENDO_CFP", "Pidiendo al Elfo traducción del mensaje de Santa");
                String cfpGenZ = translateWithElf(cfp.getContent());
                System.out.println("[Buscador] Mensaje de Santa entendido: " + cfpGenZ);

                String volunteerGenZ = RescueProtocol.wrapGenZ("I volunteer.");
                String volunteerFinnish = translateWithElf(volunteerGenZ);

                // FIPA PROPOSE vía cfp.createReply(): presenta propuesta manteniendo conversation-id,
                // protocol (FIPA_CONTRACT_NET) e in-reply-to en finlandés Para Santa.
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
            // Paso 1 (conv-santa-mission): espera ACCEPT_PROPOSAL (con runId) o REJECT_PROPOSAL tras validar en DBA Lab.
            ACLMessage msg = myAgent.blockingReceive(santaMissionTpl);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);

            try {
                // El Elfo conserva íntegro "runId=<id>" al pasar de finlandés De Santa a Gen Z (Pr3.pdf §3).
                String translated = translateWithElf(msg.getContent());
                System.out.println("[Buscador] Respuesta de Santa traducida: " + translated);

                // Solo si recibe FIPA ACCEPT_PROPOSAL pasa a step = 2 (nadie actúa antes de validar, Pr3.pdf §4).
                if (msg.getPerformative() == ACLMessage.ACCEPT_PROPOSAL) {
                    this.runId = RescueProtocol.extractRunId(translated);
                    if (this.runId <= 0) {
                        abortMission(true, "No se pudo extraer un runId válido de: " + translated);
                        return;
                    }
                    updateState("ACEPTADO", "Misión aceptada (runId=" + runId + "). Contactando con Rudolph.");
                    this.step = 2;
                } else {
                    // Ante REJECT_PROPOSAL (o fallo de protocolo), cierra con CANCEL a Rudolph y Elfo.
                    updateState("RECHAZADO", "Santa rechazó la propuesta: " + translated);
                    shutdownSupportAgents(false, runId, "Candidato rechazado por Santa");
                    finished = true;
                    myAgent.doDelete();
                }
            } catch (Exception e) {
                abortMission(true, "Error procesando validación de Santa: " + e.getMessage());
            }
        }

        private void requestFirstObjectiveFromRudolph() {
            // Paso 2 (Buscador -> Rudolph, FIPA_REQUEST, conv-rudolph-rescue):
            // FIPA REQUEST directo en JSON sin fórmulas ni Elfo (excepción Pr3.pdf §3) entregando el runId.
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
            context.applyUiPacing();
            try {
                // 1. Lectura mínima de sensores (4 POSTs -> 1-2 POSTs por paso):
                //    - Sincronización completa solo al inicio o tras REJECTED/recuperación incierta.
                //    - En celda nueva (con vecinos UNKNOWN): solo POST grid.bumpers (position y energy locales).
                //    - En celda con los 4 vecinos ya conocidos: 0 POSTs de percepción (bumpers sintéticos).
                if (forceFullSensorSync || localPos == null) {
                    this.gridState = backend.principalReadSensors(
                            runId, currentObjective.getPosition(), true, true, true, gridState);
                    if (gridState.getControl() != null) {
                        context.notifyRunUpdated(runId, gridState.getControl());
                        if (gridState.getControl().isTerminal()) {
                            abortMission(true, "Run terminado al leer sensores: " + gridState.getControl());
                            return;
                        }
                    }
                    this.localPos = gridState.getCurrentPosition();
                    this.localEnergy = gridState.getEnergy();
                    this.lastMoveControl = gridState.getControl();
                    this.forceFullSensorSync = false;
                    mentalMap.updateFromPerceptions(localPos, gridState.getBumpers());
                } else {
                    boolean needBumpers = mentalMap.countUnknownNeighbors(localPos) > 0;
                    if (needBumpers) {
                        this.gridState = backend.principalReadSensors(
                                runId, currentObjective.getPosition(), false, true, false, gridState);
                        if (gridState.getControl() != null) {
                            context.notifyRunUpdated(runId, gridState.getControl());
                            if (gridState.getControl().isTerminal()) {
                                abortMission(true, "Run terminado al leer bumpers: " + gridState.getControl());
                                return;
                            }
                        }
                        this.lastMoveControl = gridState.getControl();
                        mentalMap.updateFromPerceptions(localPos, gridState.getBumpers());
                    } else {
                        GridBumpers synthetic = mentalMap.buildSyntheticBumpers(localPos);
                        this.gridState = new GridState(localPos, currentObjective.getPosition(),
                                synthetic, localEnergy, lastMoveControl);
                        mentalMap.updateFromPerceptions(localPos, null);
                    }
                }

                context.notifyGridStep(mentalMap, localPos, currentObjective,
                        gridState.getBumpers(), localEnergy, totalSteps, planner,
                        new ArrayList<>(rescuedPositions));

                // 2. ¿Hemos llegado al objetivo actual? Verificar posición oficial antes de CONFIRM / deliver
                if (localPos.equals(currentObjective.getPosition())) {
                    boolean checkEnergy = localEnergy != null && localEnergy.isFinite();
                    this.gridState = backend.principalReadSensors(
                            runId, currentObjective.getPosition(), true, false, checkEnergy, gridState);
                    if (gridState.getControl() != null) {
                        context.notifyRunUpdated(runId, gridState.getControl());
                        if (gridState.getControl().isTerminal()) {
                            abortMission(true, "Run terminado al verificar llegada: " + gridState.getControl());
                            return;
                        }
                    }
                    this.localPos = gridState.getCurrentPosition();
                    this.localEnergy = gridState.getEnergy();
                    this.lastMoveControl = gridState.getControl();

                    if (!gridState.isAtTarget()) {
                        System.err.println("[Buscador] Desajuste de posición oficial (" + localPos
                                + " != " + currentObjective.getPosition() + "). Resincronizando sensores...");
                        this.forceFullSensorSync = true;
                        planner.clearPlan();
                        return;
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

                // 3. Comprobar energía antes de moverse
                if (localEnergy != null && !localEnergy.hasEnergy()) {
                    abortMission(true, "Energía agotada antes de alcanzar " + currentObjective);
                    return;
                }

                // 4. Seleccionar acción segura validada contra bumpers (reales o sintéticos del mapa)
                GridAction nextAction = selectValidatedSafeAction();
                if (nextAction == null) {
                    abortMission(true, "Sin camino seguro disponible hacia " + currentObjective);
                    return;
                }

                RunControl moveCtrl;
                try {
                    moveCtrl = backend.principalMove(runId, nextAction);
                } catch (DbaException moveEx) {
                    if ("ACTION_NOT_RECORDED".equals(moveEx.getErrorCode())) {
                        System.err.println("[Buscador] Movimiento incierto no registrado (" + nextAction
                                + "). Resincronizando sensores...");
                        this.forceFullSensorSync = true;
                        planner.clearPlan();
                        return;
                    }
                    throw moveEx;
                }

                this.lastMoveControl = moveCtrl;
                context.notifyRunUpdated(runId, moveCtrl);

                if (moveCtrl.isTerminal()) {
                    abortMission(true, "Run terminado tras movimiento " + nextAction + ": " + moveCtrl);
                    return;
                }

                if ("APPLIED".equalsIgnoreCase(moveCtrl.getActionStatus())) {
                    totalSteps++;
                    localPos = localPos.neighbor(nextAction);
                    if (localEnergy != null && localEnergy.isFinite()) {
                        localEnergy = new GridEnergy("FINITE", Math.max(0, localEnergy.getRemaining() - 1));
                    }
                    this.gridState = new GridState(localPos, currentObjective.getPosition(), null, localEnergy, moveCtrl);
                    if (totalSteps % 100 == 0) {
                        System.out.printf("[Buscador] Paso %d | pos=%s | objetivo=%s | energía=%s | heurística=%s%n",
                                totalSteps, localPos, currentObjective, localEnergy, planner.getHeuristicModeLabel());
                    }
                } else {
                    System.err.println("[Buscador] Movimiento no aplicado (status=" + moveCtrl.getActionStatus()
                            + ", reason=" + moveCtrl.getReasonCode() + "). Resincronizando sensores...");
                    this.forceFullSensorSync = true;
                    planner.clearPlan();
                }
            } catch (DbaException e) {
                abortMission(true, "Error DBA Lab durante la navegación: " + e.getMessage());
            }
        }

        private void confirmReindeerAndGetNextObjective() {
            // Paso 4 (Buscador -> Rudolph, FIPA_REQUEST, conv-rudolph-rescue):
            // solicita confirmar el reno recién rescatado y recibir el siguiente objetivo JSON sin Elfo.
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
                // Paso 5 (Buscador -> Santa, FIPA_REQUEST, conv-santa-delivery):
                // traduce el aviso Gen Z a Para Santa vía Elfo y envía FIPA REQUEST para que Santa verifique.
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

                // Espera bloqueante en conv-santa-delivery: Santa responderá INFORM ("HoHoHo!") o FAILURE.
                ACLMessage reply = myAgent.blockingReceive(santaDeliveryTpl);
                if (reply == null) {
                    abortMission(false, "Interrupción esperando confirmación de entrega de Santa.");
                    return;
                }
                AclLogger.logReceive(getLocalName(), reply);

                // FIPA INFORM final con "HoHoHo!": se reconoce directo sin Elfo y cierra con CANCEL.
                if (reply.getPerformative() == ACLMessage.INFORM
                        && RescueProtocol.SANTA_FINAL_CHEER.equals(reply.getContent())) {
                    // Regla explícita de Pr3.pdf: "HoHoHo!" se entiende directamente SIN llamar al Elfo
                    System.out.println("[Buscador] ¡Santa respondió '" + reply.getContent()
                            + "'! Misión de rescate completada (entendido directamente sin traducción).");
                    updateState("COMPLETADO", "HoHoHo! Misión completada en " + totalSteps + " pasos.");
                    shutdownSupportAgents(false, runId, "Misión completada con éxito (HoHoHo!)");
                    RunControl finalCtrl = null;
                    try {
                        finalCtrl = backend.getRunStatus(runId);
                    } catch (Exception ignored) {
                    }
                    context.markMissionFinished(true,
                            "HoHoHo! Misión completada en " + totalSteps + " pasos (" + rescuedPositions.size() + " renos rescatados).",
                            finalCtrl);
                } else {
                    // Si llegó FAILURE o NOT_UNDERSTOOD en finlandés De Santa, se traduce antes de informar el fallo.
                    String detail = reply.getContent();
                    if (RescueProtocol.isFromSanta(detail)) {
                        detail = translateWithElf(detail);
                    }
                    updateState("FALLO_ENTREGA", "Santa informó fallo: " + detail);
                    shutdownSupportAgents(false, runId, "Fallo en entrega: " + detail);
                    context.markMissionFinished(false, "Fallo en entrega: " + detail, lastMoveControl);
                }
            } catch (Exception e) {
                abortMission(true, "Error durante la declaración de entrega: " + e.getMessage());
                return;
            }

            finished = true;
            myAgent.doDelete();
        }

        private RescueObjective receiveRudolphObjectiveResponse() {
            // Flujo FIPA_REQUEST con Rudolph (conv-rudolph-rescue):
            // 1. Espera AGREE (compromiso previo antes de consultar DBA Lab) o FAILURE/NOT_UNDERSTOOD directo.
            ACLMessage first = myAgent.blockingReceive(rudolphTpl);
            if (first == null) {
                abortMission(true, "Interrupción esperando respuesta de Rudolph.");
                return null;
            }
            AclLogger.logReceive(getLocalName(), first);

            ACLMessage resultMsg = first;
            if (first.getPerformative() == ACLMessage.AGREE) {
                // 2. Tras AGREE, espera bloqueante el INFORM final con el JSON del siguiente objetivo.
                resultMsg = myAgent.blockingReceive(rudolphTpl);
                if (resultMsg == null) {
                    abortMission(true, "Interrupción esperando objetivo de Rudolph tras AGREE.");
                    return null;
                }
                AclLogger.logReceive(getLocalName(), resultMsg);
            }

            // Solo INFORM garantiza coordenadas válidas; FAILURE o NOT_UNDERSTOOD abortan la misión con CANCEL.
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
            shutdownSupportAgents(notifySanta, runId, reason);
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
