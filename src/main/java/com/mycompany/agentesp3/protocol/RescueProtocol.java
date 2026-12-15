package com.mycompany.agentesp3.protocol;

import com.mycompany.agentesp3.model.RescueObjective;
import jade.domain.FIPANames;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;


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

    // Traducción bidireccional del Elfo: cambia solo los marcos Gen Z <-> finlandés sin tocar <cuerpo>.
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

    // Payloads JSON para Rudolph (comunicación directa en FIPA_QUERY sin fórmulas ni Elfo).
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
