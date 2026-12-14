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
 * Agente JADE: Buscador (rol {@code PRINCIPAL} en DBA Lab).
 *
 * <p>Es el único agente que lee sensores ({@code grid.position}, {@code grid.bumpers}, {@code grid.energy})
 * y ejecuta movimientos ({@code grid.move.*}) en el mapa, conservando su {@link MentalMap} entre los 9 destinos.
 *
 * <p><b>Flujo de mensajes FIPA ACL (3 conversaciones aisladas, encadenadas siempre con {@code createReply()}):</b>
 * <ol>
 *   <li><b>Santa ↔ Buscador ({@link RescueProtocol#CONV_SANTA_MISSION}, {@code FIPA_CONTRACT_NET}):</b>
 *       <ul>
 *         <li>Recibe {@code CFP} de Santa → lo traduce vía Elfo → responde {@code cfp.createReply(PROPOSE)}.</li>
 *         <li>Recibe {@code ACCEPT_PROPOSAL} (con {@code runId}) o {@code REJECT_PROPOSAL}, guarda
 *             este último mensaje en {@code lastSantaMsg} y lo traduce vía Elfo.</li>
 *         <li>Al completar los 8 renos y llegar a la cabaña, <b>continúa la misma conversación</b>
 *             replicando directamente al {@code ACCEPT_PROPOSAL} guardado:
 *             {@code lastSantaMsg.createReply(ACLMessage.INFORM)} (Tema 3, diaps. 58 y 61).</li>
 *         <li>Recibe {@code INFORM} con {@code "HoHoHo!"} (entendido sin Elfo) y finaliza limpiamente
 *             <b>sin enviar ningún {@code CANCEL}</b>.</li>
 *       </ul>
 *   </li>
 *   <li><b>Buscador ↔ Elfo ({@link RescueProtocol#CONV_ELF_TRANSLATION}):</b>
 *       <ul>
 *         <li>En la primera traducción abre la sesión con <b>un único {@code new ACLMessage(REQUEST)}</b>
 *             y recibe {@code AGREE} (guardado en {@code lastElfMsg}).</li>
 *         <li>Cada traducción posterior encadena la conversación mediante
 *             {@code lastElfMsg.createReply(ACLMessage.QUERY_REF)} y recibe {@code INFORM_REF}.</li>
 *       </ul>
 *   </li>
 *   <li><b>Buscador ↔ Rudolph ({@link RescueProtocol#CONV_RUDOLPH_RESCUE}, {@code FIPA_QUERY}):</b>
 *       <ul>
 *         <li>Primer destino: crea un único {@code new ACLMessage(QUERY_REF)} ({@code START_MISSION}, {@code runId})
 *             en JSON directo (sin Elfo) y recibe {@code INFORM_REF} (guardado en {@code lastRudolphMsg}).</li>
 *         <li>Renos 1..8: encadena {@code lastRudolphMsg.createReply(ACLMessage.QUERY_REF)} ({@code CONFIRM_REINDEER})
 *             y recibe {@code INFORM_REF} con el siguiente reno o la cabaña ({@code CABIN}).</li>
 *       </ul>
 *   </li>
 * </ol>
 *
 * <p><b>Política de {@code CANCEL}:</b> únicamente se envía {@code CANCEL} (replicado al último mensaje de cada
 * conversación activa) si Santa rechaza al candidato o si ocurre un fallo/aborto irrecuperable en ruta.
 */
public class BuscadorAgent extends Agent {

    private MissionContext context;
    private RescueBackend backend;

    private final MentalMap mentalMap = new MentalMap();
    private final PathPlanner planner = new PathPlanner();
    private final List<GridPosition> rescuedPositions = new ArrayList<>();

    private int totalSteps = 0;
    private int elfSeq = 0;

    // Últimos mensajes recibidos en cada una de las 3 conversaciones para encadenar
    // siempre las respuestas siguientes mediante createReply() sin abrir conversaciones nuevas.
    private ACLMessage lastSantaMsg;
    private ACLMessage lastElfMsg;
    private ACLMessage lastRudolphMsg;
    private boolean rudolphCompleted = false;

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

    // =========================================================================
    // SERVICIO DE TRADUCCIÓN CON EL ELFO (1 REQUEST inicial + QUERY_REF encadenado)
    // =========================================================================

    /**
     * Traduce un mensaje entre Generación Z y finlandés utilizando al Elfo Traductor.
     *
     * <p>La primera vez que se invoca abre la sesión enviando <b>un único {@code REQUEST}</b>
     * y esperando {@code AGREE}. Todas las traducciones sucesivas reutilizan la conversación
     * mediante {@code lastElfMsg.createReply(ACLMessage.QUERY_REF)} y reciben {@code INFORM_REF}.
     */
    private String translateWithElf(String content) {
        ensureElfSessionOpened();

        String replyTag = "elf-q-" + (++elfSeq);
        ACLMessage query = lastElfMsg.createReply(ACLMessage.QUERY_REF);
        query.setProtocol(RescueProtocol.PROTO_QUERY);
        query.setReplyWith(replyTag);
        query.setContent(content);

        AclLogger.logSend(getLocalName(), query);
        send(query);

        MessageTemplate tpl = MessageTemplate.and(
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_ELF_TRANSLATION),
                MessageTemplate.MatchInReplyTo(replyTag)
        );
        ACLMessage resp = blockingReceive(tpl);
        if (resp == null) {
            throw new IllegalStateException("Interrupción esperando traducción del Elfo Traductor.");
        }
        AclLogger.logReceive(getLocalName(), resp);

        if (resp.getPerformative() != ACLMessage.INFORM_REF) {
            throw new IllegalStateException("El Elfo Traductor no pudo traducir el mensaje: " + resp.getContent());
        }
        // Guardamos el último INFORM_REF del Elfo para encadenar la siguiente traducción con createReply()
        lastElfMsg = resp;
        return resp.getContent();
    }

    /**
     * Envía el único {@code REQUEST} de apertura de sesión al Elfo si aún no se había abierto.
     */
    private void ensureElfSessionOpened() {
        if (lastElfMsg != null) {
            return;
        }
        String openTag = "elf-open-1";
        ACLMessage openReq = new ACLMessage(ACLMessage.REQUEST);
        openReq.addReceiver(new AID(context.getElfoName(), AID.ISLOCALNAME));
        openReq.setProtocol(RescueProtocol.PROTO_REQUEST);
        openReq.setConversationId(RescueProtocol.CONV_ELF_TRANSLATION);
        openReq.setOntology(RescueProtocol.ONTOLOGY_RESCUE);
        openReq.setLanguage(RescueProtocol.LANG_FINNISH_GENZ);
        openReq.setReplyWith(openTag);
        openReq.setContent("Open translation session");

        AclLogger.logSend(getLocalName(), openReq);
        send(openReq);

        MessageTemplate tpl = MessageTemplate.and(
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_ELF_TRANSLATION),
                MessageTemplate.MatchInReplyTo(openTag)
        );
        ACLMessage agreeResp = blockingReceive(tpl);
        if (agreeResp == null) {
            throw new IllegalStateException("Interrupción esperando AGREE inicial del Elfo Traductor.");
        }
        AclLogger.logReceive(getLocalName(), agreeResp);

        if (agreeResp.getPerformative() != ACLMessage.AGREE) {
            throw new IllegalStateException("El Elfo Traductor rechazó iniciar el servicio: " + agreeResp.getContent());
        }
        lastElfMsg = agreeResp;
    }

    // =========================================================================
    // CANCELACIÓN EXCLUSIVA PARA FALLOS / RECHAZOS (NUNCA EN ÉXITO)
    // =========================================================================

    private void sendCancel(ACLMessage lastMsg, String targetAgentName, String conversationId, String reason) {
        ACLMessage cancel;
        if (lastMsg != null) {
            cancel = lastMsg.createReply(ACLMessage.CANCEL);
        } else {
            cancel = new ACLMessage(ACLMessage.CANCEL);
            cancel.addReceiver(new AID(targetAgentName, AID.ISLOCALNAME));
            cancel.setConversationId(conversationId);
            cancel.setOntology(RescueProtocol.ONTOLOGY_RESCUE);
        }
        cancel.setContent(reason);
        AclLogger.logSend(getLocalName(), cancel);
        send(cancel);
    }

    /**
     * Notifica {@code CANCEL} a los agentes de soporte únicamente cuando la misión fracasa,
     * es rechazada por Santa o debe abortarse en ruta (Tema 3, diap. 50).
     */
    private void cancelSupportAgentsOnFailure(boolean includeSanta, String reason) {
        if (!rudolphCompleted) {
            sendCancel(lastRudolphMsg, context.getRudolphName(), RescueProtocol.CONV_RUDOLPH_RESCUE, reason);
        }
        sendCancel(lastElfMsg, context.getElfoName(), RescueProtocol.CONV_ELF_TRANSLATION, reason);
        if (includeSanta) {
            sendCancel(lastSantaMsg, context.getSantaName(), RescueProtocol.CONV_SANTA_MISSION, reason);
        }
    }

    // =========================================================================
    // MÁQUINA DE ESTADOS DE LA MISIÓN PRINCIPAL
    // =========================================================================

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

        // Plantillas por ConversationId: aíslan conv-santa-mission y conv-rudolph-rescue
        private final MessageTemplate santaMissionTpl =
                MessageTemplate.MatchConversationId(RescueProtocol.CONV_SANTA_MISSION);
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

        /**
         * PASO 0: Recibe el {@code CFP} de Santa, lo traduce vía Elfo, traduce su oferta Gen Z
         * a finlandés Para Santa y responde con {@code cfp.createReply(PROPOSE)}.
         */
        private void awaitSantaCfpAndPropose() {
            ACLMessage cfp = myAgent.blockingReceive(santaMissionTpl);
            if (cfp == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), cfp);
            lastSantaMsg = cfp;

            if (cfp.getPerformative() != ACLMessage.CFP) {
                abortMission(true, "Se esperaba CFP de Santa y llegó "
                        + ACLMessage.getPerformative(cfp.getPerformative()));
                return;
            }

            try {
                // Regla Pr3.pdf §3: traducir el CFP de Santa y traducir el PROPOSE antes de enviárselo
                updateState("TRADUCIENDO_CFP", "Pidiendo al Elfo traducción del CFP de Santa");
                String cfpGenZ = translateWithElf(cfp.getContent());
                System.out.println("[Buscador] Mensaje de Santa entendido: " + cfpGenZ);

                String volunteerGenZ = RescueProtocol.wrapGenZ("I volunteer.");
                String volunteerFinnish = translateWithElf(volunteerGenZ);

                ACLMessage propose = cfp.createReply(ACLMessage.PROPOSE);
                propose.setReplyWith("buscador-propose-1");
                propose.setContent(volunteerFinnish);
                AclLogger.logSend(getLocalName(), propose);
                myAgent.send(propose);

                updateState("POSTULADO", "Propuesta enviada a Santa. Esperando validación.");
                this.step = 1;
            } catch (Exception e) {
                abortMission(true, "Error traduciendo CFP/PROPOSE: " + e.getMessage());
            }
        }

        /**
         * PASO 1: Espera el {@code ACCEPT_PROPOSAL} (o {@code REJECT_PROPOSAL}) de Santa en la misma
         * conversación {@code conv-santa-mission}. Guarda ese mensaje en {@code lastSantaMsg} para
         * poder replicar directamente a él cuando se declare la entrega en la cabaña.
         */
        private void awaitSantaValidationResult() {
            ACLMessage msg = myAgent.blockingReceive(santaMissionTpl);
            if (msg == null) {
                return;
            }
            AclLogger.logReceive(getLocalName(), msg);
            lastSantaMsg = msg;

            try {
                String translated = translateWithElf(msg.getContent());
                System.out.println("[Buscador] Respuesta de Santa traducida: " + translated);

                if (msg.getPerformative() == ACLMessage.ACCEPT_PROPOSAL) {
                    this.runId = RescueProtocol.extractRunId(translated);
                    if (this.runId <= 0) {
                        abortMission(true, "No se pudo extraer un runId válido de: " + translated);
                        return;
                    }
                    updateState("ACEPTADO", "Misión aceptada (runId=" + runId + "). Consultando primer destino a Rudolph.");
                    this.step = 2;
                } else {
                    // Candidato rechazado por Santa (REJECT_PROPOSAL): cerrar agentes de soporte con CANCEL
                    updateState("RECHAZADO", "Santa rechazó la propuesta: " + translated);
                    cancelSupportAgentsOnFailure(false, "Candidato rechazado por Santa");
                    finished = true;
                    myAgent.doDelete();
                }
            } catch (Exception e) {
                abortMission(true, "Error procesando validación de Santa: " + e.getMessage());
            }
        }

        /**
         * PASO 2: Inicia la conversación {@code conv-rudolph-rescue} ({@code FIPA_QUERY}) creando
         * el único {@code new ACLMessage(QUERY_REF)} con {@code START_MISSION} y {@code runId}.
         */
        private void requestFirstObjectiveFromRudolph() {
            String replyTag = "rudolph-q-start";
            ACLMessage query = new ACLMessage(ACLMessage.QUERY_REF);
            query.addReceiver(new AID(context.getRudolphName(), AID.ISLOCALNAME));
            query.setProtocol(RescueProtocol.PROTO_QUERY);
            query.setConversationId(RescueProtocol.CONV_RUDOLPH_RESCUE);
            query.setOntology(RescueProtocol.ONTOLOGY_RESCUE);
            query.setLanguage(RescueProtocol.LANG_JSON);
            query.setReplyWith(replyTag);
            query.setContent(RescueProtocol.encodeStartRudolph(runId));

            updateState("PIDIENDO_DESTINO", "Consultando primer destino a Rudolph (runId=" + runId + ")");
            AclLogger.logSend(getLocalName(), query);
            myAgent.send(query);

            RescueObjective obj = receiveRudolphObjectiveResponse(replyTag);
            if (obj == null) {
                return;
            }
            rudolphCompleted = obj.isCabin();
            setActiveObjective(obj);
            this.step = 3;
        }

        /**
         * PASO 3: Avanza un paso hacia el objetivo actual ({@code REINDEER} o {@code CABIN})
         * optimizando lecturas HTTP y conservando el {@link MentalMap} acumulado.
         *
         * <p>Subfases de cada iteración:
         * <ol>
         *   <li><b>Lectura mínima de sensores (4 POSTs → 1-2 POSTs/paso):</b> sincronización completa al inicio
         *       o tras resincronizar; en celdas con vecinos {@code UNKNOWN} solo lee {@code grid.bumpers};
         *       en celdas con los 4 vecinos ya conocidos usa bumpers sintéticos (0 POSTs de percepción).</li>
         *   <li><b>Verificación oficial de llegada:</b> al pisar el objetivo consulta {@code grid.position}
         *       (y energía si aplica) en DBA Lab antes de avanzar a Rudolph ({@code step=4}) o Santa ({@code step=5}).</li>
         *   <li><b>Comprobación preventiva de energía finita</b> antes de emitir movimiento.</li>
         *   <li><b>Selección y ejecución de movimiento seguro:</b> planifica con {@link PathPlanner},
         *       ejecuta {@code principalMove} (resincronizando ante {@code ACTION_NOT_RECORDED} tras 503)
         *       y actualiza posición y energía locales si fue {@code APPLIED}.</li>
         * </ol>
         */
        private void navigateOneStepTowardsObjective() {
            context.applyUiPacing();
            try {
                // 1. Percepción optimizada: full sync, solo bumpers o bumpers sintéticos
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
                        // Solo necesitamos bumpers para descubrir vecinos UNKNOWN; posición y energía se mantienen locales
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
                        // Los 4 vecinos ya están en MentalMap: 0 peticiones HTTP de sensores en este paso
                        GridBumpers synthetic = mentalMap.buildSyntheticBumpers(localPos);
                        this.gridState = new GridState(localPos, currentObjective.getPosition(),
                                synthetic, localEnergy, lastMoveControl);
                        mentalMap.updateFromPerceptions(localPos, null);
                    }
                }

                context.notifyGridStep(mentalMap, localPos, currentObjective,
                        gridState.getBumpers(), localEnergy, totalSteps, planner,
                        new ArrayList<>(rescuedPositions));

                // 2. Verificación oficial de llegada en DBA Lab antes de confirmar a Rudolph o declarar a Santa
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

                    // Si el servidor discrepa de nuestra posición local, forzamos resincronización y replanificamos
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

                // 3. Control preventivo de energía antes de mover
                if (localEnergy != null && !localEnergy.hasEnergy()) {
                    abortMission(true, "Energía agotada antes de alcanzar " + currentObjective);
                    return;
                }

                // 4. Selección de acción segura y ejecución del movimiento en DBA Lab
                GridAction nextAction = selectValidatedSafeAction();
                if (nextAction == null) {
                    abortMission(true, "Sin camino seguro disponible hacia " + currentObjective);
                    return;
                }

                RunControl moveCtrl;
                try {
                    moveCtrl = backend.principalMove(runId, nextAction);
                } catch (DbaException moveEx) {
                    // Tras un 503 RESULT_UNCONFIRMED en el que /actions/last no registró el paso, resincronizar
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
                    // Actualizar posición y energía locales sin gastar POSTs adicionales en el siguiente ciclo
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
                    // Movimiento rechazado por el servidor (ej. obstáculo inesperado): forzar lectura real completa
                    System.err.println("[Buscador] Movimiento no aplicado (status=" + moveCtrl.getActionStatus()
                            + ", reason=" + moveCtrl.getReasonCode() + "). Resincronizando sensores...");
                    this.forceFullSensorSync = true;
                    planner.clearPlan();
                }
            } catch (DbaException e) {
                abortMission(true, "Error DBA Lab durante la navegación: " + e.getMessage());
            }
        }

        /**
         * PASO 4: Encadena la conversación con Rudolph mediante {@code lastRudolphMsg.createReply(QUERY_REF)}
         * para confirmar el reno recién alcanzado y consultar el siguiente objetivo.
         */
        private void confirmReindeerAndGetNextObjective() {
            GridPosition pos = gridState.getCurrentPosition();
            String replyTag = "rudolph-q-confirm-" + currentObjective.getId();

            ACLMessage query = lastRudolphMsg.createReply(ACLMessage.QUERY_REF);
            query.setReplyWith(replyTag);
            query.setContent(RescueProtocol.encodeConfirmReindeer(currentObjective.getId(), pos.getX(), pos.getY()));

            updateState("CONFIRMANDO_RENO", "Consultando siguiente destino a Rudolph tras " + currentObjective);
            AclLogger.logSend(getLocalName(), query);
            myAgent.send(query);

            RescueObjective nextObj = receiveRudolphObjectiveResponse(replyTag);
            if (nextObj == null) {
                return;
            }
            rudolphCompleted = nextObj.isCabin();
            rescuedPositions.add(currentObjective.getPosition());
            setActiveObjective(nextObj);
            this.step = 3;
        }

        /**
         * PASO 5: Declara la entrega en la cabaña a Santa.
         *
         * <p><b>Clave de protocolo:</b> no se abre ninguna conversación nueva ni se usa {@code REQUEST};
         * se continúa {@code conv-santa-mission} replicando directamente al {@code ACCEPT_PROPOSAL} guardado
         * en {@code lastSantaMsg} con performativa {@code INFORM} (Tema 3, diaps. 58 y 61).
         * Al recibir {@code "HoHoHo!"}, se comprende directamente sin Elfo y se cierra la misión
         * <b>sin enviar {@code CANCEL}</b>.
         */
        private void declareDeliveryToSanta() {
            try {
                updateState("TRADUCIENDO_ENTREGA", "Traduciendo aviso de llegada a la cabaña vía Elfo");
                String arrivedGenZ = RescueProtocol.wrapGenZ("Arrived at cabin with all reindeer.");
                String arrivedFinnish = translateWithElf(arrivedGenZ);

                // Réplica directa al ACCEPT_PROPOSAL previo en conv-santa-mission
                ACLMessage deliveryInform = lastSantaMsg.createReply(ACLMessage.INFORM);
                deliveryInform.setReplyWith("buscador-deliver-" + runId);
                deliveryInform.setContent(arrivedFinnish);

                updateState("DECLARANDO_ENTREGA", "Informando entrega en cabaña a Santa (réplica a ACCEPT_PROPOSAL)");
                AclLogger.logSend(getLocalName(), deliveryInform);
                myAgent.send(deliveryInform);

                // Esperar respuesta final en la misma conversación conv-santa-mission
                MessageTemplate replyTpl = MessageTemplate.and(
                        santaMissionTpl,
                        MessageTemplate.MatchInReplyTo("buscador-deliver-" + runId)
                );
                ACLMessage reply = myAgent.blockingReceive(replyTpl);
                if (reply == null) {
                    abortMission(false, "Interrupción esperando confirmación de entrega de Santa.");
                    return;
                }
                AclLogger.logReceive(getLocalName(), reply);

                if (reply.getPerformative() == ACLMessage.INFORM
                        && RescueProtocol.SANTA_FINAL_CHEER.equals(reply.getContent())) {
                    // Excepción Pr3.pdf §3: "HoHoHo!" se entiende directamente sin llamar al Elfo.
                    // Fin normal de la misión: NO se envía ningún CANCEL.
                    System.out.println("[Buscador] ¡Santa respondió '" + reply.getContent()
                            + "'! Misión de rescate completada (entendido directamente sin traducción).");
                    updateState("COMPLETADO", "HoHoHo! Misión completada en " + totalSteps + " pasos.");
                    RunControl finalCtrl = null;
                    try {
                        finalCtrl = backend.getRunStatus(runId);
                    } catch (Exception ignored) {
                    }
                    context.markMissionFinished(true,
                            "HoHoHo! Misión completada en " + totalSteps + " pasos (" + rescuedPositions.size() + " renos rescatados).",
                            finalCtrl);
                } else {
                    // Entrega fallida: traducir el motivo si viene en finlandés De Santa y cancelar soporte
                    String detail = reply.getContent();
                    if (RescueProtocol.isFromSanta(detail)) {
                        detail = translateWithElf(detail);
                    }
                    updateState("FALLO_ENTREGA", "Santa informó fallo: " + detail);
                    cancelSupportAgentsOnFailure(false, "Fallo en entrega: " + detail);
                    context.markMissionFinished(false, "Fallo en entrega: " + detail, lastMoveControl);
                }
            } catch (Exception e) {
                abortMission(true, "Error durante la declaración de entrega: " + e.getMessage());
                return;
            }

            finished = true;
            myAgent.doDelete();
        }

        private RescueObjective receiveRudolphObjectiveResponse(String expectedReplyTag) {
            MessageTemplate tpl = MessageTemplate.and(
                    rudolphTpl,
                    MessageTemplate.MatchInReplyTo(expectedReplyTag)
            );
            ACLMessage resp = myAgent.blockingReceive(tpl);
            if (resp == null) {
                abortMission(true, "Interrupción esperando objetivo de Rudolph.");
                return null;
            }
            AclLogger.logReceive(getLocalName(), resp);

            // FIPA_QUERY: Rudolph responde directamente con INFORM_REF (o FAILURE / NOT_UNDERSTOOD si hay error)
            if (resp.getPerformative() != ACLMessage.INFORM_REF) {
                abortMission(true, "Rudolph no pudo proporcionar objetivo ("
                        + ACLMessage.getPerformative(resp.getPerformative()) + "): " + resp.getContent());
                return null;
            }

            lastRudolphMsg = resp;
            RescueObjective obj = RescueProtocol.decodeObjective(resp.getContent());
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

        /**
         * Consulta {@link PathPlanner} y valida que la acción elegida no choque con los bumpers actuales.
         * Si una dirección propuesta estuviera bloqueada según los bumpers reales, marca el obstáculo
         * en {@link MentalMap}, invalida el plan y replanifica (hasta 4 direcciones cardinales).
         */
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
            cancelSupportAgentsOnFailure(notifySanta, reason);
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
