package com.mycompany.agentesp3.protocol;

import com.mycompany.agentesp3.model.RescueObjective;
import jade.domain.FIPANames;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Constantes, formatos lingüísticos estrictos y códecs del protocolo FIPA ACL
 * definidos en Pr3.pdf y Pr3.tutorialComunicacion.pdf.
 *
 * Reglas de idioma (Sección 3 de Pr3.pdf):
 * - Generación Z (Buscador) : "Bro <cuerpo> En Plan"
 * - Para Santa (Finlandés)  : "Rakas Joulupukki <cuerpo> Kiitos"
 * - De Santa (Finlandés)    : "Hyvää joulua <cuerpo> Nähdään pian"
 * - Despedida final Santa   : "HoHoHo!" (sin inicio ni fin, sin pasar por el elfo)
 */
public final class RescueProtocol {

    private RescueProtocol() {}

    // Nombres locales canónicos de los 4 agentes JADE
    public static final String AGENT_SANTA = "santa";
    public static final String AGENT_BUSCADOR = "buscador";
    public static final String AGENT_RUDOLPH = "rudolph";
    public static final String AGENT_ELFO = "elfo";

    // Identificadores de conversación (ConversationId): aíslan cada hilo lógico
    // entre pares concretos de agentes (Pr3.tutorialComunicacion.pdf §§1 y 3)
    // para evitar que se mezclen mensajes de Santa, Elfo y Rudolph.
    public static final String CONV_SANTA_MISSION = "conv-santa-mission";
    public static final String CONV_SANTA_DELIVERY = "conv-santa-delivery";
    public static final String CONV_ELF_TRANSLATION = "conv-elf-translation";
    public static final String CONV_RUDOLPH_RESCUE = "conv-rudolph-rescue";

    // Protocolos de interacción FIPA estándar (Pr3.tutorialComunicacion.pdf §1):
    // - FIPA_CONTRACT_NET (Santa <-> Buscador): CFP -> PROPOSE -> ACCEPT_PROPOSAL / REJECT_PROPOSAL.
    // - FIPA_REQUEST (Buscador <-> Elfo/Rudolph y entrega a Santa): REQUEST -> (AGREE) -> INFORM / FAILURE.
    // - Performativas transversales: NOT_UNDERSTOOD (formato/acto inválido) y CANCEL (cierre o aborto).
    public static final String PROTO_CONTRACT_NET = FIPANames.InteractionProtocol.FIPA_CONTRACT_NET;
    public static final String PROTO_REQUEST = FIPANames.InteractionProtocol.FIPA_REQUEST;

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
    // Excepción de Pr3.pdf §3: en FIPA_REQUEST (conv-rudolph-rescue) no aplican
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
