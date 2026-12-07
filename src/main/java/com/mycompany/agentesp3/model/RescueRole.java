package com.mycompany.agentesp3.model;

/**
 * Roles oficiales registrados en DBA Lab para la Práctica 3 (Rescate en Grid).
 * El elfo traductor opera exclusivamente por JADE y no tiene rol en DBA Lab.
 */
public enum RescueRole {
    SANTA,
    PRINCIPAL,
    RUDOLPH;

    public static RescueRole fromCode(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return null;
        }
        try {
            return RescueRole.valueOf(roleCode.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
