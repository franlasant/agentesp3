package com.mycompany.agentesp3.model;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Metadatos detallados de un reto de rescate (GET /api/v1/challenges/{challengeId}),
 * incluyendo los participantes oficiales (SANTA, PRINCIPAL, RUDOLPH) y sus capacidades.
 */
public final class RescueChallengeInfo {

    public static final class ParticipantInfo {
        private final RescueRole role;
        private final long agentTypeId;
        private final String agentTypeCode;
        private final boolean isDefault;
        private final Set<String> sensorCodes;
        private final Set<String> actionCodes;

        public ParticipantInfo(RescueRole role, long agentTypeId, String agentTypeCode,
                               boolean isDefault, Set<String> sensorCodes, Set<String> actionCodes) {
            this.role = role;
            this.agentTypeId = agentTypeId;
            this.agentTypeCode = agentTypeCode;
            this.isDefault = isDefault;
            this.sensorCodes = Collections.unmodifiableSet(new HashSet<>(sensorCodes));
            this.actionCodes = Collections.unmodifiableSet(new HashSet<>(actionCodes));
        }

        public RescueRole getRole() { return role; }
        public long getAgentTypeId() { return agentTypeId; }
        public String getAgentTypeCode() { return agentTypeCode; }
        public boolean isDefault() { return isDefault; }
        public Set<String> getSensorCodes() { return sensorCodes; }
        public Set<String> getActionCodes() { return actionCodes; }

        public boolean hasSensor(String sensorCode) {
            return sensorCodes.contains(sensorCode);
        }

        public boolean hasAction(String actionCode) {
            return actionCodes.contains(actionCode);
        }

        @Override
        public String toString() {
            return String.format("%s(agentTypeId=%d, sensors=%s, actions=%s)",
                    role, agentTypeId, sensorCodes, actionCodes);
        }
    }

    private final long challengeId;
    private final String name;
    private final String code;
    private final String environmentType;
    private final String missionType;
    private final Map<RescueRole, ParticipantInfo> participants;

    public RescueChallengeInfo(long challengeId, String name, String code,
                               String environmentType, String missionType,
                               Map<RescueRole, ParticipantInfo> participants) {
        this.challengeId = challengeId;
        this.name = name != null ? name : ("Challenge-" + challengeId);
        this.code = code != null ? code : "";
        this.environmentType = environmentType != null ? environmentType : "GRID_2D";
        this.missionType = missionType != null ? missionType : "RESCUE";
        this.participants = Collections.unmodifiableMap(new EnumMap<>(participants));
    }

    /** Parsea el detalle JSON de {@code GET /api/v1/challenges/{id}} extrayendo los 3 roles oficiales. */
    public static RescueChallengeInfo fromDetailJson(JSONObject json) {
        long id = json.getLong("id");
        String name = json.optString("name", json.optString("title", json.optString("code", "Rescue-" + id)));
        String code = json.optString("code", "");
        String envType = json.optString("environmentType", "GRID_2D");
        String missionType = json.optString("missionType", "RESCUE");

        Map<RescueRole, ParticipantInfo> map = new EnumMap<>(RescueRole.class);
        JSONArray agents = json.optJSONArray("agents");
        if (agents != null) {
            for (int i = 0; i < agents.length(); i++) {
                JSONObject a = agents.getJSONObject(i);
                RescueRole role = RescueRole.fromCode(a.optString("roleCode", ""));
                if (role == null) {
                    continue;
                }
                long typeId = a.getLong("agentTypeId");
                String typeCode = a.optString("agentTypeCode", role.name());
                boolean isDef = a.optBoolean("isDefault", false);
                Set<String> sensors = extractStringSet(a.optJSONArray("sensorCodes"));
                Set<String> actions = extractStringSet(a.optJSONArray("actionCodes"));
                map.put(role, new ParticipantInfo(role, typeId, typeCode, isDef, sensors, actions));
            }
        }
        return new RescueChallengeInfo(id, name, code, envType, missionType, map);
    }

    private static Set<String> extractStringSet(JSONArray arr) {
        Set<String> set = new HashSet<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                set.add(arr.getString(i));
            }
        }
        return set;
    }

    public long getChallengeId() { return challengeId; }
    public String getName() { return name; }
    public String getCode() { return code; }
    public String getEnvironmentType() { return environmentType; }
    public String getMissionType() { return missionType; }

    public ParticipantInfo getParticipant(RescueRole role) {
        return participants.get(role);
    }

    public long getAgentTypeId(RescueRole role) {
        ParticipantInfo info = participants.get(role);
        if (info == null) {
            throw new IllegalStateException("El reto " + challengeId + " no define el participante " + role);
        }
        return info.getAgentTypeId();
    }

    /** Comprueba que el reto incluya los 3 participantes obligatorios: SANTA, PRINCIPAL y RUDOLPH. */
    public boolean hasAllRescueRoles() {
        return participants.containsKey(RescueRole.SANTA)
                && participants.containsKey(RescueRole.PRINCIPAL)
                && participants.containsKey(RescueRole.RUDOLPH);
    }

    public Map<RescueRole, ParticipantInfo> getParticipants() {
        return participants;
    }

    @Override
    public String toString() {
        return String.format("RescueChallenge[id=%d, name=%s, roles=%s]",
                challengeId, name, participants.keySet());
    }
}
