package com.mycompany.agentesp3;

import com.mycompany.agentesp3.api.DbaClient;
import com.mycompany.agentesp3.model.RescueChallengeInfo;
import com.mycompany.agentesp3.model.RescueRole;
import java.util.List;

/**
 * Utilidad de diagnóstico para verificar la conectividad con DBA Lab y listar
 * los retos de Rescate (GRID_2D / RESCUE) junto a sus 3 roles oficiales (SANTA, PRINCIPAL, RUDOLPH).
 */
public class TestConexion {

    public static void main(String[] args) {
        System.out.println("=========================================================");
        System.out.println("   Prueba de Conexión DBA Lab · Práctica 3 (Rescate)     ");
        System.out.println("=========================================================");
        try {
            DbaClient client = DbaClient.fromEnvOrConfig();
            System.out.println("URL configurada: " + client.getBaseUrl());
            System.out.println("Consultando retos de rescate...");

            List<RescueChallengeInfo> rescueList = client.findRescueChallenges();
            System.out.println("Conexión exitosa. Retos RESCUE encontrados: " + rescueList.size());
            System.out.println("---------------------------------------------------------");

            int idx = 1;
            for (RescueChallengeInfo ch : rescueList) {
                System.out.printf("Reto #%d: ID=%d | %s (%s)%n",
                        idx++, ch.getChallengeId(), ch.getName(), ch.getCode());
                for (RescueRole role : RescueRole.values()) {
                    RescueChallengeInfo.ParticipantInfo p = ch.getParticipant(role);
                    if (p != null) {
                        System.out.printf("   - %-9s agentTypeId=%d | sensors=%s | actions=%s%n",
                                role, p.getAgentTypeId(), p.getSensorCodes(), p.getActionCodes());
                    }
                }
            }
            System.out.println("=========================================================");
        } catch (Exception e) {
            System.err.println("Error al conectar con DBA Lab: " + e.getMessage());
            e.printStackTrace();
        }
    }
}
