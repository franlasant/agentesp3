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
 * 1. Misión completa de rescate de 8 renos + cabaña -> SUCCEEDED (RESCUE_DELIVERED) + "HoHoHo!".
 * 2. Rechazo de candidato en sorteo -> RESCUE_CANDIDATE_REJECTED y cierre limpio de los 4 agentes.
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
            assertTrue(ctx.getTotalRescued() == 8, "Deben haberse rescatado los 8 renos (actual=" + ctx.getTotalRescued() + ")");

            // Verificar que Santa envió "HoHoHo!" exacto y que NO se pidió traducción al Elfo para "HoHoHo!"
            boolean santaSentHoHoHo = observedMessages.stream()
                    .anyMatch(m -> m.contains("INFORM|" + RescueProtocol.CONV_SANTA_DELIVERY + "|HoHoHo!"));
            boolean elfTranslatedHoHoHo = observedMessages.stream()
                    .anyMatch(m -> m.contains(RescueProtocol.CONV_ELF_TRANSLATION + "|HoHoHo!"));
            assertTrue(santaSentHoHoHo, "Santa debe enviar INFORM con contenido exacto 'HoHoHo!'");
            assertTrue(!elfTranslatedHoHoHo, "El buscador debe entender 'HoHoHo!' directamente sin llamar al Elfo");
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
        } finally {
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
