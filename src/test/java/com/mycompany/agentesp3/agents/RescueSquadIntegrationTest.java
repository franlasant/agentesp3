package com.mycompany.agentesp3.agents;

import com.mycompany.agentesp3.api.MockRescueBackend;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.model.RunStatus;
import com.mycompany.agentesp3.model.grid.GridPosition;
import com.mycompany.agentesp3.protocol.AclLogger;
import com.mycompany.agentesp3.protocol.RescueProtocol;
import jade.core.Profile;
import jade.core.ProfileImpl;
import jade.core.Runtime;
import jade.wrapper.AgentContainer;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Test de integración real con JADE: despliega los 4 agentes (Santa, Buscador, Rudolph, Elfo)
 * en un contenedor JADE en memoria y verifica de extremo a extremo:
 * 1. Misión completa de rescate de 8 renos + cabaña -> SUCCEEDED (RESCUE_DELIVERED) + "HoHoHo!",
 *    validando las reglas FIPA ACL (sin CANCEL en éxito, entrega por INFORM en conv-santa-mission,
 *    1 único REQUEST inicial al Elfo seguido de QUERY-REF/INFORM-REF, y QUERY-REF/INFORM-REF con Rudolph).
 * 2. Rechazo de candidato en sorteo -> RESCUE_CANDIDATE_REJECTED, envío de CANCEL solo por fallo/rechazo
 *    y cierre silencioso del Elfo sin mensajes innecesarios de retorno.
 */
public class RescueSquadIntegrationTest {

    public void testFullFourAgentJadeRescueMission() throws Exception {
        MockRescueBackend mock = MockRescueBackend.createRovaniemi15x15(0L);
        List<String> observedMessages = new CopyOnWriteArrayList<>();

        AclLogger.clearListeners();
        AclLogger.addListener((ts, dir, sender, receiver, perf, conv, content) ->
                observedMessages.add(sender + "->" + receiver + "|" + perf + "|" + conv + "|" + content));

        MissionContext ctx = MissionContext.createDefault(mock, "t1");
        AgentContainer container = startTestContainer(11991);
        try {
            launchFourAgents(container, ctx);
            boolean completed = ctx.awaitCompletion(25, TimeUnit.SECONDS);
            assertTrue(completed, "La misión multiagente JADE debe completarse dentro del timeout");
            assertTrue(Boolean.TRUE.equals(ctx.getMissionSucceeded()),
                    "La misión debe terminar con éxito: " + ctx.getFinalSummary());

            RunControl finalCtrl = ctx.getFinalControl();
            assertTrue(finalCtrl != null && finalCtrl.getRunStatus() == RunStatus.SUCCEEDED,
                    "El estado final oficial debe ser SUCCEEDED");
            assertTrue("RESCUE_DELIVERED".equals(finalCtrl.getReasonCode()),
                    "El motivo oficial debe ser RESCUE_DELIVERED");
            assertTrue(ctx.getTotalRescued() == 8,
                    "Deben haberse rescatado los 8 renos (actual=" + ctx.getTotalRescued() + ")");

            // 1. Verificar Santa <-> Buscador en una sola conversación (conv-santa-mission)
            boolean buscadorInformedDelivery = observedMessages.stream()
                    .anyMatch(m -> m.startsWith("buscador_t1->santa_t1|INFORM|"
                            + RescueProtocol.CONV_SANTA_MISSION + "|Rakas Joulupukki "));
            boolean buscadorSentRequestToSanta = observedMessages.stream()
                    .anyMatch(m -> m.startsWith("buscador_t1->santa_t1|REQUEST|"));
            boolean santaSentHoHoHo = observedMessages.stream()
                    .anyMatch(m -> m.equals("santa_t1->buscador_t1|INFORM|"
                            + RescueProtocol.CONV_SANTA_MISSION + "|HoHoHo!"));
            boolean elfTranslatedHoHoHo = observedMessages.stream()
                    .anyMatch(m -> m.contains(RescueProtocol.CONV_ELF_TRANSLATION + "|HoHoHo!"));
            assertTrue(buscadorInformedDelivery,
                    "El buscador debe declarar la entrega replicando con INFORM en conv-santa-mission");
            assertTrue(!buscadorSentRequestToSanta,
                    "El buscador no debe usar REQUEST para hablar con Santa");
            assertTrue(santaSentHoHoHo,
                    "Santa debe enviar INFORM con contenido exacto 'HoHoHo!' en conv-santa-mission");
            assertTrue(!elfTranslatedHoHoHo,
                    "El buscador debe entender 'HoHoHo!' directamente sin llamar al Elfo");

            // 2. Cero mensajes CANCEL en una misión completada con éxito
            long cancelCount = observedMessages.stream()
                    .filter(m -> m.contains("|CANCEL|"))
                    .count();
            assertTrue(cancelCount == 0,
                    "En una misión exitosa no debe enviarse ningún CANCEL (actual=" + cancelCount + ")");

            // 3. Buscador <-> Elfo: exactamente 1 REQUEST inicial (+ AGREE) y luego QUERY-REF / INFORM-REF
            long elfRequests = observedMessages.stream()
                    .filter(m -> m.startsWith("buscador_t1->elfo_t1|REQUEST|"))
                    .count();
            long elfAgrees = observedMessages.stream()
                    .filter(m -> m.startsWith("elfo_t1->buscador_t1|AGREE|"))
                    .count();
            long elfQueries = observedMessages.stream()
                    .filter(m -> m.startsWith("buscador_t1->elfo_t1|QUERY-REF|"))
                    .count();
            long elfInformRefs = observedMessages.stream()
                    .filter(m -> m.startsWith("elfo_t1->buscador_t1|INFORM-REF|"))
                    .count();
            assertTrue(elfRequests == 1, "Al Elfo solo se le debe enviar 1 REQUEST inicial (actual=" + elfRequests + ")");
            assertTrue(elfAgrees == 1, "El Elfo debe responder 1 AGREE inicial (actual=" + elfAgrees + ")");
            assertTrue(elfQueries == 4 && elfInformRefs == 4,
                    "Las 4 traducciones deben usar QUERY-REF/INFORM-REF (q=" + elfQueries + ", r=" + elfInformRefs + ")");

            // 4. Buscador <-> Rudolph: protocolo FIPA Query (QUERY-REF -> INFORM-REF), sin REQUEST ni AGREE
            long rudolphQueries = observedMessages.stream()
                    .filter(m -> m.startsWith("buscador_t1->rudolph_t1|QUERY-REF|"))
                    .count();
            long rudolphInformRefs = observedMessages.stream()
                    .filter(m -> m.startsWith("rudolph_t1->buscador_t1|INFORM-REF|"))
                    .count();
            long rudolphRequestsOrAgrees = observedMessages.stream()
                    .filter(m -> m.contains("rudolph_t1") && (m.contains("|REQUEST|") || m.contains("|AGREE|")))
                    .count();
            assertTrue(rudolphQueries == 9 && rudolphInformRefs == 9,
                    "Rudolph debe atender 9 QUERY-REF y 9 INFORM-REF (q=" + rudolphQueries + ", r=" + rudolphInformRefs + ")");
            assertTrue(rudolphRequestsOrAgrees == 0,
                    "Con Rudolph no se debe usar REQUEST ni AGREE repetitivos");
        } finally {
            AclLogger.clearListeners();
            container.kill();
        }
    }

    public void testCandidateRejectionCleanShutdown() throws Exception {
        MockRescueBackend rejectingMock = new MockRescueBackend(
                "Test Rechazo", 10, 10, Set.of(),
                new GridPosition(0, 0),
                List.of(new GridPosition(1, 1)),
                new GridPosition(2, 2),
                false, 100, true, 0L);

        List<String> observedMessages = new CopyOnWriteArrayList<>();
        AclLogger.clearListeners();
        AclLogger.addListener((ts, dir, sender, receiver, perf, conv, content) ->
                observedMessages.add(sender + "->" + receiver + "|" + perf + "|" + conv + "|" + content));

        MissionContext ctx = MissionContext.createDefault(rejectingMock, "t2");
        AgentContainer container = startTestContainer(11992);
        try {
            launchFourAgents(container, ctx);
            boolean completed = ctx.awaitCompletion(15, TimeUnit.SECONDS);
            assertTrue(completed, "El escenario de rechazo debe finalizar limpiamente");
            assertTrue(Boolean.FALSE.equals(ctx.getMissionSucceeded()), "La misión debe marcarse como no superada");
            assertTrue(ctx.getFinalControl() != null
                            && "RESCUE_CANDIDATE_REJECTED".equals(ctx.getFinalControl().getReasonCode()),
                    "El motivo oficial debe ser RESCUE_CANDIDATE_REJECTED");

            // Esperar brevemente a que Buscador traduzca el REJECT-PROPOSAL y envíe CANCEL a Rudolph y Elfo
            long deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline) {
                long cancels = observedMessages.stream().filter(m -> m.contains("|CANCEL|")).count();
                if (cancels >= 2) {
                    break;
                }
                Thread.sleep(40L);
            }

            boolean canceledRudolph = observedMessages.stream()
                    .anyMatch(m -> m.startsWith("buscador_t2->rudolph_t2|CANCEL|" + RescueProtocol.CONV_RUDOLPH_RESCUE));
            boolean canceledElf = observedMessages.stream()
                    .anyMatch(m -> m.startsWith("buscador_t2->elfo_t2|CANCEL|" + RescueProtocol.CONV_ELF_TRANSLATION));
            boolean elfRepliedAfterCancel = observedMessages.stream()
                    .anyMatch(m -> m.startsWith("elfo_t2->buscador_t2|INFORM|"));

            assertTrue(canceledRudolph, "Ante rechazo/fallo debe enviarse CANCEL a Rudolph");
            assertTrue(canceledElf, "Ante rechazo/fallo debe enviarse CANCEL al Elfo");
            assertTrue(!elfRepliedAfterCancel,
                    "El Elfo no debe devolver ningún mensaje INFORM innecesario al recibir CANCEL");
        } finally {
            AclLogger.clearListeners();
            container.kill();
        }
    }

    private AgentContainer startTestContainer(int port) {
        Runtime rt = Runtime.instance();
        rt.setCloseVM(false);
        Profile p = new ProfileImpl();
        p.setParameter(Profile.MAIN_HOST, "127.0.0.1");
        p.setParameter(Profile.MAIN_PORT, String.valueOf(port));
        p.setParameter(Profile.LOCAL_HOST, "127.0.0.1");
        p.setParameter(Profile.LOCAL_PORT, String.valueOf(port));
        p.setParameter(Profile.NO_MTP, "true");
        return rt.createMainContainer(p);
    }

    private void launchFourAgents(AgentContainer container, MissionContext ctx) throws Exception {
        container.createNewAgent(ctx.getElfoName(), ElfoTraductorAgent.class.getName(), null).start();
        container.createNewAgent(ctx.getRudolphName(), RudolphAgent.class.getName(), null).start();
        container.createNewAgent(ctx.getBuscadorName(), BuscadorAgent.class.getName(), null).start();
        container.createNewAgent(ctx.getSantaName(), SantaAgent.class.getName(), null).start();
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
