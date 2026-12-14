package com.mycompany.agentesp3;

import com.mycompany.agentesp3.agents.MissionContext;
import com.mycompany.agentesp3.api.DbaClient;
import com.mycompany.agentesp3.api.DbaRescueBackend;
import com.mycompany.agentesp3.api.MockRescueBackend;
import com.mycompany.agentesp3.api.RescueBackend;
import com.mycompany.agentesp3.gui.RescueMonitorGui;
import com.mycompany.agentesp3.model.RescueChallengeInfo;
import jade.core.Profile;
import jade.core.ProfileImpl;
import jade.core.Runtime;
import jade.wrapper.AgentContainer;
import jade.wrapper.AgentController;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Arrays;
import java.util.List;
import java.util.Scanner;
import java.util.concurrent.TimeUnit;

/**
 * Punto de entrada principal para la Práctica 3 de DBA (Rescate Multiagente en Grid 2D).
 *
 * Modos de ejecución:
 * - './run.sh server'          : Levanta el Main-Container JADE persistente (localhost:1099).
 * - './run.sh rescue [reto]'   : Lanza los 4 agentes JADE (Santa, Buscador, Rudolph, Elfo) contra DBA Lab + GUI.
 * - './run.sh sim [1|2|3]'     : Lanza los 4 agentes JADE reales en modo simulador offline + GUI.
 */
public class Main {

    public static final String DEFAULT_JADE_HOST = "localhost";
    public static final int DEFAULT_JADE_PORT = 1099;

    public static void main(String[] args) {
        System.out.println("============================================================");
        System.out.println("  DBA Lab - Práctica 3: Rescate Multiagente en Grid (JADE) ");
        System.out.println("============================================================");

        String mode = (args != null && args.length > 0) ? args[0].trim().toLowerCase() : null;
        String arg2 = (args != null && args.length > 1)
                ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim()
                : null;

        // Modo 0: servidor Main-Container JADE persistente (opcional para múltiples terminales)
        if ("server".equalsIgnoreCase(mode) || "platform".equalsIgnoreCase(mode)) {
            startJadeMainContainerServer();
            return;
        }

        if (mode == null || mode.isEmpty()) {
            mode = promptMode();
            if ("server".equalsIgnoreCase(mode)) {
                startJadeMainContainerServer();
                return;
            }
        }

        // Modo 1: simulador local offline con 4 agentes JADE reales + MockRescueBackend
        if ("sim".equalsIgnoreCase(mode) || "gui".equalsIgnoreCase(mode) || "demo".equalsIgnoreCase(mode)) {
            int scenario = 1;
            if (arg2 != null && !arg2.isBlank()) {
                try {
                    scenario = Integer.parseInt(arg2.replace("#", "").trim());
                } catch (NumberFormatException ignored) {
                }
            }
            long delayMs = scenario >= 4 ? 12L : (scenario == 3 ? 10L : 55L);
            String envDelay = System.getenv("DBA_REQUEST_DELAY_MS");
            if (envDelay != null && !envDelay.isBlank()) {
                try {
                    delayMs = Math.max(0L, Long.parseLong(envDelay.trim()));
                } catch (NumberFormatException ignored) {
                }
            }
            RescueBackend mockBackend = MockRescueBackend.createScenario(scenario, delayMs);
            launchRescueSquad(mockBackend);
            return;
        }

        // Modo 2: ejecución real contra el servidor DBA Lab (descubre retos RESCUE y arranca los 4 agentes)
        try {
            DbaClient client = DbaClient.fromEnvOrConfig();
            System.out.println("URL DBA Lab: " + client.getBaseUrl());
            List<RescueChallengeInfo> challenges = client.findRescueChallenges();
            if (challenges.isEmpty()) {
                System.err.println("No se encontraron retos de tipo GRID_2D / RESCUE en DBA Lab.");
                return;
            }

            System.out.println("Retos de Rescate disponibles (" + challenges.size() + "):");
            for (int i = 0; i < challenges.size(); i++) {
                RescueChallengeInfo ch = challenges.get(i);
                System.out.printf("  [%d] ID=%d | %s | roles=%s%n",
                        i + 1, ch.getChallengeId(), ch.getName(), ch.getParticipants().keySet());
            }

            if ((arg2 == null || arg2.isBlank()) && System.console() != null) {
                System.out.print("Selecciona reto (1.." + challenges.size() + " o nombre) [1]: ");
                Scanner sc = new Scanner(System.in);
                if (sc.hasNextLine()) {
                    String line = sc.nextLine().trim();
                    if (!line.isEmpty()) {
                        arg2 = line;
                    }
                }
            }

            RescueChallengeInfo selected = client.resolveRescueChallenge(challenges, arg2);
            if (selected == null) {
                System.err.println("No se encontró ningún reto RESCUE que coincida con: " + arg2);
                return;
            }
            System.out.println("Reto seleccionado: " + selected);
            RescueBackend backend = new DbaRescueBackend(client, selected);
            launchRescueSquad(backend);
        } catch (Exception e) {
            System.err.println("Error al conectar con DBA Lab: " + e.getMessage());
            System.err.println("Asegúrate de estar en la red UGR/VPN y tener configurado config.properties (o DBA_TOKEN).");
            System.err.println("Consejo: puedes probar el sistema completo offline con: ./run.sh sim 1");
        }
    }

    /**
     * Arranca el contenedor JADE (periférico si ya hay Main-Container, o autónomo)
     * junto con la GUI de monitorización y los 4 agentes de la Práctica 3.
     */
    private static void launchRescueSquad(RescueBackend backend) {
        boolean peripheral = !("true".equalsIgnoreCase(System.getenv("JADE_STANDALONE")))
                && isMainContainerActive(DEFAULT_JADE_HOST, DEFAULT_JADE_PORT);

        String suffix = peripheral ? String.valueOf(System.currentTimeMillis() % 100000) : "";
        MissionContext context = MissionContext.createDefault(backend, suffix);

        RescueMonitorGui gui = RescueMonitorGui.createAndAttach(context, backend.getChallengeInfo().getName());

        try {
            Runtime rt = Runtime.instance();
            AgentContainer container;
            if (peripheral) {
                System.out.println("🔗 Main-Container detectado en " + DEFAULT_JADE_HOST + ":" + DEFAULT_JADE_PORT
                        + ". Conectando escuadrón en contenedor periférico...");
                Profile p = new ProfileImpl();
                p.setParameter(Profile.MAIN_HOST, DEFAULT_JADE_HOST);
                p.setParameter(Profile.MAIN_PORT, String.valueOf(DEFAULT_JADE_PORT));
                p.setParameter(Profile.LOCAL_HOST, DEFAULT_JADE_HOST);
                p.setParameter(Profile.CONTAINER_NAME, "Rescue-Squad-" + suffix);
                container = rt.createAgentContainer(p);
            } else {
                System.out.println("🚀 Iniciando plataforma JADE local con los 4 agentes de rescate...");
                Profile p = new ProfileImpl();
                p.setParameter(Profile.MAIN_HOST, DEFAULT_JADE_HOST);
                p.setParameter(Profile.MAIN_PORT, String.valueOf(DEFAULT_JADE_PORT));
                p.setParameter(Profile.LOCAL_HOST, DEFAULT_JADE_HOST);
                p.setParameter(Profile.LOCAL_PORT, String.valueOf(DEFAULT_JADE_PORT));
                p.setParameter(Profile.NO_MTP, "true");
                if ("true".equalsIgnoreCase(System.getenv("JADE_GUI"))) {
                    p.setParameter(Profile.GUI, "true");
                }
                container = rt.createMainContainer(p);
            }

            // Orden de arranque: primero receptores (Elfo, Rudolph, Buscador) para garantizar
            // sus colas activas antes de que Santa envíe el CFP inicial en conv-santa-mission.
            AgentController elfo = container.createNewAgent(
                    context.getElfoName(),
                    "com.mycompany.agentesp3.agents.ElfoTraductorAgent", null);
            AgentController rudolph = container.createNewAgent(
                    context.getRudolphName(),
                    "com.mycompany.agentesp3.agents.RudolphAgent", null);
            AgentController buscador = container.createNewAgent(
                    context.getBuscadorName(),
                    "com.mycompany.agentesp3.agents.BuscadorAgent", null);
            AgentController santa = container.createNewAgent(
                    context.getSantaName(),
                    "com.mycompany.agentesp3.agents.SantaAgent", null);

            elfo.start();
            rudolph.start();
            buscador.start();
            santa.start();

            System.out.printf("Agentes JADE desplegados: [%s, %s, %s, %s]%n",
                    context.getSantaName(), context.getBuscadorName(),
                    context.getRudolphName(), context.getElfoName());

            // En modo headless (-NoGui), esperar a que termine la misión y cerrar limpiamente el contenedor JADE
            if (gui == null) {
                boolean done = context.awaitCompletion(24, TimeUnit.HOURS);
                System.out.println("============================================================");
                System.out.println("Resultado misión: " + (Boolean.TRUE.equals(context.getMissionSucceeded()) ? "EXITO" : "FALLO")
                        + " | " + context.getFinalSummary());
                System.out.println("============================================================");
                if (done) {
                    Thread.sleep(300L);
                    container.kill();
                    if (!peripheral) {
                        System.exit(Boolean.TRUE.equals(context.getMissionSucceeded()) ? 0 : 1);
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("Error iniciando agentes en JADE: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private static void startJadeMainContainerServer() {
        if (isMainContainerActive(DEFAULT_JADE_HOST, DEFAULT_JADE_PORT)) {
            System.out.println("ℹ️ El Main-Container JADE ya está activo en "
                    + DEFAULT_JADE_HOST + ":" + DEFAULT_JADE_PORT);
            return;
        }
        boolean useGui = !"false".equalsIgnoreCase(System.getenv("JADE_GUI"));
        String[] jadeArgs = useGui
                ? new String[]{"-gui", "-name", "dba_server_p3", "-local-host", DEFAULT_JADE_HOST,
                    "-local-port", String.valueOf(DEFAULT_JADE_PORT)}
                : new String[]{"-name", "dba_server_p3", "-local-host", DEFAULT_JADE_HOST,
                    "-local-port", String.valueOf(DEFAULT_JADE_PORT)};
        jade.Boot.main(jadeArgs);
    }

    public static boolean isMainContainerActive(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 250);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static String promptMode() {
        if (System.console() == null) {
            return "rescue";
        }
        System.out.println("Selecciona modo de ejecución:");
        System.out.println("  [0] Levantar servidor JADE Main-Container (GUI persistente)");
        System.out.println("  [1] Misión de Rescate contra DBA Lab (por defecto)");
        System.out.println("  [2] Simulación local offline (4 agentes JADE + GUI)");
        System.out.print("Opción [1]: ");
        try {
            Scanner sc = new Scanner(System.in);
            if (sc.hasNextLine()) {
                String line = sc.nextLine().trim();
                if ("0".equals(line) || "server".equalsIgnoreCase(line)) return "server";
                if ("2".equals(line) || "sim".equalsIgnoreCase(line)) return "sim";
            }
        } catch (Exception ignored) {
        }
        return "rescue";
    }
}
