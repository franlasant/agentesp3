package com.mycompany.agentesp3.protocol;

import com.mycompany.agentesp3.model.RescueObjective;
import jade.domain.FIPANames;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Constantes, metadatos FIPA ACL, formatos lingüísticos estrictos y códecs del protocolo
 * multiagente definidos en Pr3.pdf, Pr3.tutorialComunicacion.pdf y Tema3-comunicacion.pdf.
 *
 * <p><b>Arquitectura de conversaciones (3 conversaciones aisladas, 1 mensaje raíz por hilo):</b>
 * <ol>
 *   <li><b>{@link #CONV_SANTA_MISSION} ({@link #PROTO_CONTRACT_NET}) — Santa ↔ Buscador:</b>
 *       <ul>
 *         <li>Único mensaje raíz: Santa crea {@code new ACLMessage(CFP)}.</li>
 *         <li>Buscador responde con {@code cfp.createReply(PROPOSE)}.</li>
 *         <li>Santa valida en DBA Lab y responde con {@code propose.createReply(ACCEPT_PROPOSAL)}
 *             (entregando {@code runId}) o {@code propose.createReply(REJECT_PROPOSAL)}.</li>
 *         <li>Tras rescatar los 8 renos y alcanzar la cabaña, el Buscador continúa <b>esta misma
 *             conversación</b> replicando al último {@code ACCEPT_PROPOSAL} recibido mediante
 *             {@code acceptProposal.createReply(INFORM)} (Tema 3, diaps. 58 y 61).</li>
 *         <li>Santa ejecuta {@code grid.rescue.deliver} y responde con {@code deliveryMsg.createReply(INFORM)}
 *             y contenido exacto {@code "HoHoHo!"} (o {@code FAILURE} si la entrega falla).</li>
 *       </ul>
 *   </li>
 *   <li><b>{@link #CONV_ELF_TRANSLATION} ({@link #PROTO_REQUEST} inicial + {@link #PROTO_QUERY} encadenado) — Buscador ↔ Elfo:</b>
 *       <ul>
 *         <li>Único mensaje raíz: Buscador crea {@code new ACLMessage(REQUEST)} para abrir la sesión
 *             de traducción (un único {@code REQUEST} inicial, Pr3.tutorialComunicacion.pdf §4).</li>
 *         <li>Elfo acepta el servicio con {@code request.createReply(AGREE)}.</li>
 *         <li>Cada traducción posterior encadena la conversación mediante {@code lastElfMsg.createReply(QUERY_REF)}
 *             y el Elfo responde con {@code query.createReply(INFORM_REF)} (Tema 3, diaps. 39–42)
 *             o {@code NOT_UNDERSTOOD} si el formato incumple las fórmulas exactas.</li>
 *       </ul>
 *   </li>
 *   <li><b>{@link #CONV_RUDOLPH_RESCUE} ({@link #PROTO_QUERY}) — Buscador ↔ Rudolph:</b>
 *       <ul>
 *         <li>Único mensaje raíz: Buscador crea {@code new ACLMessage(QUERY_REF)} con {@code START_MISSION} y {@code runId}.</li>
 *         <li>Rudolph consulta DBA Lab ({@code FIRST}) y responde directamente {@code query.createReply(INFORM_REF)}
 *             con el primer reno en JSON (sin {@code AGREE} repetitivos).</li>
 *         <li>Para cada uno de los 8 renos, Buscador encadena {@code lastRudolphMsg.createReply(QUERY_REF)}
 *             con {@code CONFIRM_REINDEER} y Rudolph responde {@code query.createReply(INFORM_REF)} con el
 *             siguiente destino hasta entregar {@code CABIN}, momento en que Rudolph finaliza autónomamente.</li>
 *       </ul>
 *   </li>
 * </ol>
 *
 * <p><b>Uso estricto de {@code CANCEL} (Tema 3, diap. 50):</b>
 * en misiones exitosas ({@code "HoHoHo!"}) no se envía ningún {@code CANCEL} ni acuse innecesario.
 * {@code CANCEL} se reserva exclusivamente para abortos por error, agotamiento de energía o
 * rechazo en la validación, y el receptor cierra su comportamiento sin devolver mensajes adicionales.
 *
 * <p><b>Reglas de idioma (Sección 3 de Pr3.pdf):</b>
 * <ul>
 *   <li>Generación Z (Buscador) : {@code "Bro <cuerpo> En Plan"}</li>
 *   <li>Para Santa (Finlandés)  : {@code "Rakas Joulupukki <cuerpo> Kiitos"}</li>
 *   <li>De Santa (Finlandés)    : {@code "Hyvää joulua <cuerpo> Nähdään pian"}</li>
 *   <li>Despedida final Santa   : {@code "HoHoHo!"} (sin inicio ni fin, sin pasar por el Elfo)</li>
 * </ul>
 */
public final class RescueProtocol {

    private RescueProtocol() {}

    // Nombres locales canónicos de los 4 agentes JADE
    public static final String AGENT_SANTA = "santa";
    public static final String AGENT_BUSCADOR = "buscador";
    public static final String AGENT_RUDOLPH = "rudolph";
    public static final String AGENT_ELFO = "elfo";

    // Identificadores de conversación (ConversationId): exactamente 3 conversaciones activas
    // para aislar cada pareja de agentes sin crear conversaciones duplicadas para la entrega.
    public static final String CONV_SANTA_MISSION = "conv-santa-mission";
    public static final String CONV_ELF_TRANSLATION = "conv-elf-translation";
    public static final String CONV_RUDOLPH_RESCUE = "conv-rudolph-rescue";

    // Protocolos de interacción FIPA estándar (Tema 3, diaps. 22, 26–42, 56–62)
    public static final String PROTO_CONTRACT_NET = FIPANames.InteractionProtocol.FIPA_CONTRACT_NET;
    public static final String PROTO_REQUEST = FIPANames.InteractionProtocol.FIPA_REQUEST;
    public static final String PROTO_QUERY = FIPANames.InteractionProtocol.FIPA_QUERY;

    // Ontología y lenguajes de contenido explícitos (Tema 3, diaps. 19–21)
    public static final String ONTOLOGY_RESCUE = "dba-rescue-ontology";
    public static final String LANG_FINNISH_GENZ = "finnish-genz";
    public static final String LANG_JSON = "application/json";

    // Expresiones exactas de inicio y fin (respetando mayúsculas, tildes y espacio separador)
    public static final String GENZ_PREFIX = "Bro ";
    public static final String GENZ_SUFFIX = " En Plan";

    public static final String TO_SANTA_PREFIX = "Rakas Joulupukki ";
    public static final String TO_SANTA_SUFFIX = " Kiitos";

    public static final String FROM_SANTA_PREFIX = "Hyvää joulua ";
    public static final String FROM_SANTA_SUFFIX = " Nähdään pian";

    // Excepción explícita (Pr3.pdf §3): Santa envía "HoHoHo!" en el INFORM final
    // sin expresiones de inicio ni fin, y el Buscador lo interpreta directo sin Elfo.
    public static final String SANTA_FINAL_CHEER = "HoHoHo!";

    private static final Pattern RUN_ID_PATTERN = Pattern.compile("runId=(\\d+)");

    // =========================================================================
    // ENVOLTORIO Y EXTRACCIÓN DE EXPRESIONES DE IDIOMA
    // =========================================================================

    public static String wrapGenZ(String body) {
        return GENZ_PREFIX + body.trim() + GENZ_SUFFIX;
    }

    public static String wrapToSanta(String body) {
        return TO_SANTA_PREFIX + body.trim() + TO_SANTA_SUFFIX;
    }

    public static String wrapFromSanta(String body) {
        return FROM_SANTA_PREFIX + body.trim() + FROM_SANTA_SUFFIX;
    }

    public static boolean isGenZ(String content) {
        return content != null
                && content.startsWith(GENZ_PREFIX)
                && content.endsWith(GENZ_SUFFIX)
                && content.length() > GENZ_PREFIX.length() + GENZ_SUFFIX.length();
    }

    public static boolean isToSanta(String content) {
        return content != null
                && content.startsWith(TO_SANTA_PREFIX)
                && content.endsWith(TO_SANTA_SUFFIX)
                && content.length() > TO_SANTA_PREFIX.length() + TO_SANTA_SUFFIX.length();
    }

    public static boolean isFromSanta(String content) {
        return content != null
                && content.startsWith(FROM_SANTA_PREFIX)
                && content.endsWith(FROM_SANTA_SUFFIX)
                && content.length() > FROM_SANTA_PREFIX.length() + FROM_SANTA_SUFFIX.length();
    }

    public static String unwrapGenZ(String content) {
        if (!isGenZ(content)) {
            throw new IllegalArgumentException("Mensaje no cumple formato Generación Z: " + content);
        }
        return content.substring(GENZ_PREFIX.length(), content.length() - GENZ_SUFFIX.length());
    }

    public static String unwrapToSanta(String content) {
        if (!isToSanta(content)) {
            throw new IllegalArgumentException("Mensaje no cumple formato Para Santa: " + content);
        }
        return content.substring(TO_SANTA_PREFIX.length(), content.length() - TO_SANTA_SUFFIX.length());
    }

    public static String unwrapFromSanta(String content) {
        if (!isFromSanta(content)) {
            throw new IllegalArgumentException("Mensaje no cumple formato De Santa: " + content);
        }
        return content.substring(FROM_SANTA_PREFIX.length(), content.length() - FROM_SANTA_SUFFIX.length());
    }

    /**
     * Traducción bidireccional del Elfo:
     * - "Bro <cuerpo> En Plan" -> "Rakas Joulupukki <cuerpo> Kiitos"
     * - "Hyvää joulua <cuerpo> Nähdään pian" -> "Bro <cuerpo> En Plan"
     * Conserva el cuerpo íntegro (identificadores, coordenadas y datos de misión).
     * Devuelve null si el mensaje no tiene un formato válido.
     */
    public static String translateElf(String content) {
        if (isGenZ(content)) {
            return wrapToSanta(unwrapGenZ(content));
        }
        if (isFromSanta(content)) {
            return wrapGenZ(unwrapFromSanta(content));
        }
        return null;
    }

    public static long extractRunId(String text) {
        if (text == null) {
            return -1L;
        }
        Matcher m = RUN_ID_PATTERN.matcher(text);
        if (m.find()) {
            try {
                return Long.parseLong(m.group(1));
            } catch (NumberFormatException ignored) {
            }
        }
        return -1L;
    }

    // =========================================================================
    // PAYLOADS ESTRUCTURADOS PARA LA COMUNICACIÓN CON RUDOLPH (SIN TRADUCCIÓN)
    // Excepción de Pr3.pdf §3: en FIPA_QUERY (conv-rudolph-rescue) no aplican
    // las fórmulas Gen Z / finlandés ni pasa por el Elfo; se intercambian JSON.
    // =========================================================================

    public static String encodeStartRudolph(long runId) {
        JSONObject obj = new JSONObject();
        obj.put("action", "START_MISSION");
        obj.put("runId", runId);
        return obj.toString();
    }

    public static String encodeConfirmReindeer(int objectiveId, int x, int y) {
        JSONObject obj = new JSONObject();
        obj.put("action", "CONFIRM_REINDEER");
        obj.put("objectiveId", objectiveId);
        obj.put("x", x);
        obj.put("y", y);
        return obj.toString();
    }

    public static String encodeObjective(RescueObjective objective) {
        return objective.toJson().toString();
    }

    public static RescueObjective decodeObjective(String jsonStr) {
        return RescueObjective.fromJson(new JSONObject(jsonStr));
    }
}
