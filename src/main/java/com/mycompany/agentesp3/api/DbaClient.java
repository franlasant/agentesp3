package com.mycompany.agentesp3.api;

import com.mycompany.agentesp3.model.RescueChallengeInfo;
import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.RescueRole;
import com.mycompany.agentesp3.model.RunControl;
import com.mycompany.agentesp3.model.grid.GridAction;
import com.mycompany.agentesp3.model.grid.GridBumpers;
import com.mycompany.agentesp3.model.grid.GridEnergy;
import com.mycompany.agentesp3.model.grid.GridPosition;
import com.mycompany.agentesp3.model.grid.GridState;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Cliente HTTP thread-safe para la API de DBA Lab (Práctica 3 - Rescate en Grid).
 *
 * Implementa todas las rutas descritas en la guía oficial:
 * - Descubrimiento de retos RESCUE (GET /api/v1/challenges y /challenges/{id}) y roles SANTA, PRINCIPAL, RUDOLPH.
 * - Prefijo común por participante: /api/v1/runs/{runId}/agents/{agentTypeId}/...
 * - Control de tasa global sincronizado (protección térmica >= 500 ms y prevención de 409 RUN_BUSY).
 * - Recuperación ante resultados inciertos (503 RESULT_UNCONFIRMED / fallo de red en POST /actions)
 *   mediante GET /actions/last y GET /actions/{actionId} sin duplicar sorteos, recogidas ni movimientos.
 * - Cierre automático de runs huérfanos (.active_run_id + ShutdownHook de la JVM).
 */
public class DbaClient {

    private static final Path ACTIVE_RUN_FILE = Paths.get(".active_run_id");
    public static final long DEFAULT_REQUEST_DELAY_MS = 500L;

    /** Bloqueo global compartido entre hilos de agentes para respetar el delay y evitar 409 RUN_BUSY */
    private static final Object RATE_LIMIT_LOCK = new Object();
    private static long lastRequestTimestampMs = 0L;

    private final HttpClient http;
    private final String baseUrl;
    private final String token;
    private final long requestDelayMs;
    private volatile long currentActiveRunId = -1L;
    private final AtomicBoolean shutdownHookRegistered = new AtomicBoolean(false);

    /** Último actionId confirmado por cada agentTypeId para validar recuperación con /actions/last */
    private final Map<Long, Long> lastConfirmedActionIds = new ConcurrentHashMap<>();

    /** Listener opcional para reflejar eventos HTTP en la GUI */
    private volatile Consumer<String> eventListener;

    public DbaClient(String baseUrl, String token) {
        this(baseUrl, token, DEFAULT_REQUEST_DELAY_MS);
    }

    public DbaClient(String baseUrl, String token, long requestDelayMs) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("La URL de DBA Lab no puede ser nula ni vacía.");
        }
        if (token == null || token.isBlank() || token.contains("<INSERTAR_TOKEN_DBALAB>")) {
            throw new IllegalArgumentException(
                    "Token de DBA Lab no configurado. Define DBA_TOKEN o edita config.properties con tu token personal.");
        }

        String url = baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        this.baseUrl = url;
        this.token = token.trim();
        this.requestDelayMs = Math.max(0L, requestDelayMs);

        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        registerJvmShutdownHook();
        logEvent("Cliente DBA Lab inicializado (" + this.baseUrl + "), delay=" + this.requestDelayMs + " ms");
    }

    /**
     * Carga credenciales y retardo respetando prioridad: variables de entorno
     * ({@code DBA_LAB_URL}, {@code DBA_TOKEN}, {@code DBA_REQUEST_DELAY_MS}) y luego {@code config.properties}.
     */
    public static DbaClient fromEnvOrConfig() {
        String url = System.getenv("DBA_LAB_URL");
        String token = System.getenv("DBA_TOKEN");
        String delayStr = System.getenv("DBA_REQUEST_DELAY_MS");
        if (delayStr == null) {
            delayStr = System.getenv("DBA_DELAY_MS");
        }

        if (url == null || token == null || delayStr == null) {
            Path configPath = Paths.get("config.properties");
            if (Files.exists(configPath)) {
                Properties props = new Properties();
                try (InputStream in = Files.newInputStream(configPath)) {
                    props.load(in);
                    if (url == null) url = props.getProperty("DBA_LAB_URL");
                    if (token == null) token = props.getProperty("DBA_TOKEN");
                    if (delayStr == null) {
                        delayStr = props.getProperty("DBA_REQUEST_DELAY_MS", props.getProperty("DBA_DELAY_MS"));
                    }
                } catch (IOException ignored) {
                }
            }
        }

        if (url == null || url.isBlank() || token == null || token.isBlank()) {
            throw new IllegalStateException(
                    "Faltan credenciales de DBA Lab. Configura DBA_LAB_URL y DBA_TOKEN como variables de entorno "
                            + "o copia config.properties.template a config.properties con tu token personal.");
        }

        long delayMs = DEFAULT_REQUEST_DELAY_MS;
        if (delayStr != null && !delayStr.isBlank()) {
            try {
                delayMs = Long.parseLong(delayStr.trim());
            } catch (NumberFormatException ignored) {
            }
        }

        return new DbaClient(url, token, delayMs);
    }

    public void setEventListener(Consumer<String> eventListener) {
        this.eventListener = eventListener;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public long getRequestDelayMs() {
        return requestDelayMs;
    }

    private void logEvent(String msg) {
        System.out.println("[DbaClient] " + msg);
        Consumer<String> listener = this.eventListener;
        if (listener != null) {
            listener.accept(msg);
        }
    }

    // =========================================================================
    // 1. DESCUBRIMIENTO DE RETOS DE RESCATE Y PARTICIPANTES
    // =========================================================================

    public JSONArray getChallenges() throws DbaException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/challenges"))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();

        String body = sendRequest(request, true);
        try {
            String trimmed = body.trim();
            if (trimmed.startsWith("{")) {
                JSONObject obj = new JSONObject(trimmed);
                if (obj.has("challenges")) {
                    return obj.getJSONArray("challenges");
                }
            }
            return new JSONArray(trimmed);
        } catch (JSONException e) {
            throw new DbaException("Respuesta inesperada al listar retos: " + body, e);
        }
    }

    public JSONObject getChallengeDetail(long challengeId) throws DbaException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/challenges/" + challengeId))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();

        String body = sendRequest(request, true);
        return parseJsonObject(body);
    }

    /**
     * Descubre todos los retos de rescate (environmentType=GRID_2D y missionType=RESCUE).
     */
    public List<RescueChallengeInfo> findRescueChallenges() throws DbaException {
        JSONArray all = getChallenges();
        List<RescueChallengeInfo> result = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject summary = all.getJSONObject(i);
            if (!"GRID_2D".equalsIgnoreCase(summary.optString("environmentType"))) {
                continue;
            }
            String missionType = summary.optString("missionType", "");
            long id = summary.getLong("id");
            if ("RESCUE".equalsIgnoreCase(missionType)) {
                JSONObject detail = getChallengeDetail(id);
                RescueChallengeInfo info = RescueChallengeInfo.fromDetailJson(detail);
                if (info.hasAllRescueRoles()) {
                    result.add(info);
                }
            } else if (missionType.isEmpty()) {
                // Si el listado resumido no incluye missionType, comprobamos el detalle
                JSONObject detail = getChallengeDetail(id);
                if ("RESCUE".equalsIgnoreCase(detail.optString("missionType", ""))) {
                    RescueChallengeInfo info = RescueChallengeInfo.fromDetailJson(detail);
                    if (info.hasAllRescueRoles()) {
                        result.add(info);
                    }
                }
            }
        }
        return result;
    }

    /**
     * Selecciona un reto RESCUE sin acoplar IDs fijos: acepta índice 1..N, "id:123", ID exacto o texto (ej. "M1").
     */
    public RescueChallengeInfo resolveRescueChallenge(String selector) throws DbaException {
        return resolveRescueChallenge(findRescueChallenges(), selector);
    }

    /**
     * Selecciona un reto RESCUE a partir de una lista ya descubierta (evita duplicar llamadas HTTP al arrancar).
     */
    public RescueChallengeInfo resolveRescueChallenge(List<RescueChallengeInfo> rescueChallenges, String selector) {
        if (rescueChallenges == null || rescueChallenges.isEmpty()) {
            return null;
        }
        if (selector == null || selector.isBlank()) {
            return rescueChallenges.get(0);
        }

        String clean = selector.trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1).trim();
        }

        if (clean.toLowerCase().startsWith("id:") || clean.toLowerCase().startsWith("id=")) {
            try {
                long targetId = Long.parseLong(clean.substring(3).trim());
                for (RescueChallengeInfo info : rescueChallenges) {
                    if (info.getChallengeId() == targetId) {
                        return info;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }

        try {
            int num = Integer.parseInt(clean);
            if (num >= 1 && num <= rescueChallenges.size()) {
                return rescueChallenges.get(num - 1);
            }
            for (RescueChallengeInfo info : rescueChallenges) {
                if (info.getChallengeId() == num) {
                    return info;
                }
            }
        } catch (NumberFormatException ignored) {
        }

        String lower = clean.toLowerCase();
        for (RescueChallengeInfo info : rescueChallenges) {
            String text = (info.getName() + " " + info.getCode()).toLowerCase();
            if (text.contains(lower)) {
                return info;
            }
        }
        return null;
    }

    // =========================================================================
    // 2. CICLO DE VIDA DEL RUN
    // =========================================================================

    /**
     * Inicia una nueva partida en DBA Lab ({@code POST /api/v1/runs}) cerrando antes cualquier
     * run huérfano guardado en {@code .active_run_id} para no agotar el cupo de partidas activas.
     */
    public RunControl startRun(long challengeId) throws DbaException {
        closePreviousOrphanRunIfNeeded();
        lastConfirmedActionIds.clear();

        JSONObject payload = new JSONObject();
        payload.put("challengeId", challengeId);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/runs"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();

        String body = sendRequest(request, false);
        JSONObject result = parseJsonObject(body);
        RunControl ctrl = RunControl.fromJson(result);
        trackControlState(ctrl);
        logEvent("POST /runs -> " + ctrl);
        return ctrl;
    }

    public RunControl getRunStatus(long runId) throws DbaException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/runs/" + runId))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();

        String body = sendRequest(request, true);
        RunControl ctrl = RunControl.fromJson(parseJsonObject(body));
        trackControlState(ctrl);
        return ctrl;
    }

    public JSONObject closeRun(long runId) throws DbaException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/v1/runs/" + runId + "/close"))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();

        try {
            String body = sendRequest(request, false);
            logEvent("POST /runs/" + runId + "/close -> OK");
            return parseJsonObject(body);
        } finally {
            if (this.currentActiveRunId == runId) {
                this.currentActiveRunId = -1L;
            }
            clearSavedRunId();
        }
    }

    // =========================================================================
    // 3. OPERACIONES POR PARTICIPANTE (/api/v1/runs/{runId}/agents/{agentTypeId})
    // =========================================================================

    private String participantBasePath(long runId, long agentTypeId) {
        return baseUrl + "/api/v1/runs/" + runId + "/agents/" + agentTypeId;
    }

    /**
     * Ejecuta una acción para un participante concreto ({@code POST .../actions}) con recuperación
     * idempotente ante {@code 503 RESULT_UNCONFIRMED} o corte de red mediante {@code /actions/last}.
     */
    public RunControl sendParticipantAction(long runId, long agentTypeId, String actionCode, JSONObject requestBody)
            throws DbaException {
        JSONObject payload = new JSONObject();
        payload.put("actionCode", actionCode);
        if (requestBody != null) {
            payload.put("request", requestBody);
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(participantBasePath(runId, agentTypeId) + "/actions"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(20))
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();

        try {
            String body = sendRequest(request, false);
            JSONObject json = parseJsonObject(body);
            RunControl ctrl = RunControl.fromJson(json);
            if (ctrl.getActionId() > 0) {
                lastConfirmedActionIds.put(agentTypeId, ctrl.getActionId());
            }
            trackControlState(ctrl);
            boolean routineMove = actionCode.startsWith("grid.move.")
                    && ctrl.isActive()
                    && "APPLIED".equalsIgnoreCase(ctrl.getActionStatus());
            if (!routineMove) {
                logEvent("POST /agents/" + agentTypeId + "/actions [" + actionCode + "] -> " + ctrl);
            }
            return ctrl;
        } catch (DbaException e) {
            if (e.getStatusCode() == 503 || e.getStatusCode() == -1) {
                logEvent("Resultado incierto (" + e.getErrorCode() + ") en " + actionCode
                        + " para agentTypeId=" + agentTypeId + ". Recuperando via /actions/last...");
                return recoverParticipantAction(runId, agentTypeId, actionCode, requestBody, e);
            }
            throw e;
        }
    }

    public JSONObject getParticipantPerception(long runId, long agentTypeId, String sensorId) throws DbaException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(participantBasePath(runId, agentTypeId) + "/perceptions/" + sensorId))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();

        String body = sendRequest(request, true);
        JSONObject json = parseJsonObject(body);
        trackControlState(RunControl.fromJson(json));
        return json;
    }

    public JSONObject getParticipantLastAction(long runId, long agentTypeId) throws DbaException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(participantBasePath(runId, agentTypeId) + "/actions/last"))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();

        return parseJsonObject(sendRequest(request, true));
    }

    public JSONObject getParticipantActionById(long runId, long agentTypeId, long actionId) throws DbaException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(participantBasePath(runId, agentTypeId) + "/actions/" + actionId))
                .header("Authorization", "Bearer " + token)
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();

        return parseJsonObject(sendRequest(request, true));
    }

    /**
     * Recuperación de acción incierta según guía oficial:
     * consulta /actions/last, verifica actionId > último confirmado y coincidencia de input,
     * y si sigue en STARTED consulta /actions/{actionId} con pausa hasta finalizar.
     * Si la acción NO quedó registrada en el servidor, nunca finge éxito: devuelve estado terminal
     * o lanza ACTION_NOT_RECORDED para que el agente resincronice o aborte limpiamente.
     */
    private RunControl recoverParticipantAction(long runId, long agentTypeId, String actionCode,
                                                JSONObject requestBody, DbaException originalError) throws DbaException {
        long prevActionId = lastConfirmedActionIds.getOrDefault(agentTypeId, -1L);
        try {
            JSONObject lastJson = null;
            try {
                lastJson = getParticipantLastAction(runId, agentTypeId);
            } catch (DbaException lastEx) {
                if (lastEx.getStatusCode() != 404) {
                    throw lastEx;
                }
            }

            if (lastJson != null) {
                long actId = lastJson.optLong("actionId", -1L);
                String actStatus = lastJson.optString("actionStatus", "");

                boolean isNewer = actId > prevActionId;
                boolean matchesCode = matchesActionInput(lastJson, actionCode, requestBody);

                if (isNewer && matchesCode) {
                    int polls = 0;
                    while ("STARTED".equalsIgnoreCase(actStatus) && polls < 20) {
                        polls++;
                        try {
                            Thread.sleep(250L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new DbaException("Interrumpido esperando resolución de acción " + actId, ie);
                        }
                        lastJson = getParticipantActionById(runId, agentTypeId, actId);
                        actStatus = lastJson.optString("actionStatus", "");
                    }
                    if ("STARTED".equalsIgnoreCase(actStatus)) {
                        throw originalError;
                    }
                    RunControl recovered = RunControl.fromJson(lastJson);
                    if (actId > 0) {
                        lastConfirmedActionIds.put(agentTypeId, actId);
                    }
                    trackControlState(recovered);
                    logEvent("Acción recuperada [" + actionCode + "] actionId=" + actId + " -> " + recovered);
                    return recovered;
                }
            }

            RunControl current = getRunStatus(runId);
            if (current.isTerminal()) {
                return current;
            }
            throw new DbaException(503, "ACTION_NOT_RECORDED",
                    "La acción " + actionCode + " no quedó registrada en DBA Lab tras respuesta incierta.");
        } catch (DbaException recoveryEx) {
            if ("ACTION_NOT_RECORDED".equals(recoveryEx.getErrorCode())) {
                throw recoveryEx;
            }
            throw originalError;
        }
    }

    private boolean matchesActionInput(JSONObject recordJson, String actionCode, JSONObject requestBody) {
        JSONObject input = recordJson.optJSONObject("input");
        if (input == null) {
            return true;
        }
        String recCode = input.optString("actionCode", "");
        if (!recCode.isEmpty() && !actionCode.equalsIgnoreCase(recCode)) {
            return false;
        }
        if (requestBody != null && input.has("request") && !input.isNull("request")) {
            JSONObject recReq = input.optJSONObject("request");
            if (recReq != null && requestBody.has("kind")) {
                return requestBody.optString("kind").equalsIgnoreCase(recReq.optString("kind"));
            }
        }
        return true;
    }

    // =========================================================================
    // 4. OPERACIONES DE ALTO NIVEL POR ROL (SANTA, RUDOLPH, PRINCIPAL)
    // =========================================================================

    public RunControl santaValidate(long runId, long santaTypeId) throws DbaException {
        return sendParticipantAction(runId, santaTypeId, "grid.rescue.validate", null);
    }

    public RunControl santaDeliver(long runId, long santaTypeId) throws DbaException {
        return sendParticipantAction(runId, santaTypeId, "grid.rescue.deliver", null);
    }

    public RunControl rudolphActivateFirst(long runId, long rudolphTypeId) throws DbaException {
        JSONObject req = new JSONObject();
        req.put("kind", "FIRST");
        return sendParticipantAction(runId, rudolphTypeId, "grid.rescue.next-objective", req);
    }

    public RunControl rudolphConfirmAndAdvance(long runId, long rudolphTypeId, int objectiveId) throws DbaException {
        JSONObject req = new JSONObject();
        req.put("kind", "CONFIRM");
        req.put("objectiveId", objectiveId);
        return sendParticipantAction(runId, rudolphTypeId, "grid.rescue.next-objective", req);
    }

    public RescueObjective rudolphReadObjective(long runId, long rudolphTypeId) throws DbaException {
        JSONObject json = getParticipantPerception(runId, rudolphTypeId, "grid.rescue.objective");
        RescueObjective obj = RescueObjective.fromPerceptionJson(json);
        logEvent("POST /agents/" + rudolphTypeId + "/perceptions/grid.rescue.objective -> " + obj);
        return obj;
    }

    public RunControl principalMove(long runId, long principalTypeId, GridAction action) throws DbaException {
        return sendParticipantAction(runId, principalTypeId, action.getActionCode(), null);
    }

    public GridState principalReadSensors(long runId, long principalTypeId, boolean hasEnergySensor,
                                          GridPosition currentTarget) throws DbaException {
        return principalReadSensors(runId, principalTypeId, hasEnergySensor,
                currentTarget, true, true, true, null);
    }

    public GridState principalReadSensors(long runId, long principalTypeId, boolean hasEnergySensor,
                                          GridPosition currentTarget, boolean readPosition,
                                          boolean readBumpers, boolean readEnergy,
                                          GridState previousState) throws DbaException {
        GridPosition pos = previousState != null ? previousState.getCurrentPosition() : null;
        GridBumpers bumpers = previousState != null ? previousState.getBumpers() : null;
        GridEnergy energy = previousState != null ? previousState.getEnergy() : GridEnergy.unlimited();
        RunControl ctrl = previousState != null ? previousState.getControl() : null;

        if (readPosition) {
            JSONObject posJson = getParticipantPerception(runId, principalTypeId, "grid.position");
            ctrl = RunControl.fromJson(posJson);
            if (ctrl.isTerminal()) {
                return new GridState(pos, currentTarget, bumpers, energy, ctrl);
            }
            pos = GridPosition.fromJson(posJson);
        }

        if (readBumpers) {
            JSONObject bumpersJson = getParticipantPerception(runId, principalTypeId, "grid.bumpers");
            ctrl = RunControl.fromJson(bumpersJson);
            if (ctrl.isTerminal()) {
                return new GridState(pos, currentTarget, bumpers, energy, ctrl);
            }
            bumpers = GridBumpers.fromJson(bumpersJson);
        }

        if (readEnergy && hasEnergySensor) {
            JSONObject energyJson = getParticipantPerception(runId, principalTypeId, "grid.energy");
            ctrl = RunControl.fromJson(energyJson);
            if (energyJson.has("value") && !energyJson.isNull("value")) {
                energy = GridEnergy.fromJson(energyJson);
            }
        }
        return new GridState(pos, currentTarget, bumpers, energy, ctrl);
    }

    // =========================================================================
    // 5. CONTROL TÉRMICO SINCRONIZADO, HTTP Y CIERRE DE RUNS HUÉRFANOS
    // =========================================================================

    /** Registra un {@code ShutdownHook} en la JVM para cerrar limpiamente el run activo ante Ctrl+C. */
    private void registerJvmShutdownHook() {
        if (shutdownHookRegistered.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                long runToClose = this.currentActiveRunId;
                if (runToClose <= 0) {
                    runToClose = readSavedRunId();
                }
                if (runToClose > 0) {
                    System.out.println("\n[ShutdownHook] Aborto detectado. Cerrando run " + runToClose + " en DBA Lab...");
                    try {
                        closeRun(runToClose);
                    } catch (Exception ignored) {
                        clearSavedRunId();
                    }
                }
            }, "dba-lab-p3-run-closer"));
        }
    }

    private void closePreviousOrphanRunIfNeeded() {
        long previousRunId = readSavedRunId();
        if (previousRunId > 0) {
            logEvent("Detectado run previo sin cerrar (runId=" + previousRunId + "). Cerrándolo...");
            try {
                closeRun(previousRunId);
            } catch (DbaException e) {
                logEvent("Run previo " + previousRunId + " ya cerrado/expirado (" + e.getErrorCode() + ").");
                clearSavedRunId();
            }
        }
    }

    private void trackControlState(RunControl ctrl) {
        if (ctrl == null) return;
        if (ctrl.isActive() && ctrl.getRunId() > 0) {
            this.currentActiveRunId = ctrl.getRunId();
            saveRunId(ctrl.getRunId());
        } else if (ctrl.isTerminal()) {
            this.currentActiveRunId = -1L;
            clearSavedRunId();
        }
    }

    private void saveRunId(long runId) {
        try {
            Files.writeString(ACTIVE_RUN_FILE, Long.toString(runId), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
    }

    private long readSavedRunId() {
        try {
            if (Files.exists(ACTIVE_RUN_FILE)) {
                String content = Files.readString(ACTIVE_RUN_FILE, StandardCharsets.UTF_8).trim();
                if (!content.isEmpty()) {
                    return Long.parseLong(content);
                }
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    private void clearSavedRunId() {
        try {
            Files.deleteIfExists(ACTIVE_RUN_FILE);
        } catch (IOException ignored) {
        }
    }

    /**
     * Sincroniza la tasa global de peticiones entre hilos de agentes para respetar el retardo
     * configurado ({@code DEFAULT_REQUEST_DELAY_MS = 500 ms}) y evitar respuestas {@code 409 RUN_BUSY}.
     */
    private void applyGlobalRequestDelay() {
        if (this.requestDelayMs <= 0) {
            return;
        }
        synchronized (RATE_LIMIT_LOCK) {
            long now = System.currentTimeMillis();
            long waitMs = (lastRequestTimestampMs + this.requestDelayMs) - now;
            if (waitMs > 0) {
                try {
                    Thread.sleep(waitMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            lastRequestTimestampMs = System.currentTimeMillis();
        }
    }

    /**
     * Envía una petición HTTP respetando el limitador de tasa global, reintentando automáticamente
     * ante {@code 409 RUN_BUSY} (backoff incremental) y ante fallos transitorios de red si {@code retryable=true}.
     */
    private String sendRequest(HttpRequest request, boolean retryable) throws DbaException {
        int maxAttempts = retryable ? 3 : 1;
        int busyRetries = 0;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            applyGlobalRequestDelay();
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                String responseBody = response.body();

                if (status < 200 || status >= 300) {
                    String errorCode = "HTTP_" + status;
                    String message = responseBody;
                    try {
                        JSONObject errObj = new JSONObject(responseBody);
                        if (errObj.has("code")) errorCode = errObj.getString("code");
                        if (errObj.has("message")) message = errObj.getString("message");
                    } catch (Exception ignored) {
                    }
                    // 409 RUN_BUSY indica concurrencia transitoria (la petición NO se aplicó): backoff corto
                    if (status == 409 && "RUN_BUSY".equalsIgnoreCase(errorCode) && busyRetries < 3) {
                        busyRetries++;
                        attempt--;
                        try {
                            Thread.sleep(200L * busyRetries);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new DbaException("Operación interrumpida durante backoff RUN_BUSY", ie);
                        }
                        continue;
                    }
                    throw new DbaException(status, errorCode, message);
                }
                return responseBody;
            } catch (IOException e) {
                if (attempt >= maxAttempts) {
                    throw new DbaException(
                            "Error de conexión con DBA Lab" + (retryable ? " tras " + maxAttempts + " intentos" : "") + ": " + e.getMessage(),
                            e);
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new DbaException("Operación interrumpida durante reintento", ie);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DbaException("Operación interrumpida: " + e.getMessage(), e);
            }
        }
        throw new DbaException("Error inesperado en sendRequest");
    }

    private JSONObject parseJsonObject(String jsonStr) throws DbaException {
        try {
            return new JSONObject(jsonStr);
        } catch (JSONException e) {
            throw new DbaException("Respuesta JSON no válida de DBA Lab: " + jsonStr, e);
        }
    }
}
