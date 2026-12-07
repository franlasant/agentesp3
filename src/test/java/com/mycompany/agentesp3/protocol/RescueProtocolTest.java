package com.mycompany.agentesp3.protocol;

import com.mycompany.agentesp3.model.RescueObjective;
import com.mycompany.agentesp3.model.grid.GridPosition;

/**
 * Tests unitarios del protocolo FIPA ACL y las reglas estrictas de idioma de Pr3.pdf.
 */
public class RescueProtocolTest {

    public void testGenZToSantaTranslation() {
        String genZ = RescueProtocol.wrapGenZ("I volunteer.");
        assertEquals("Bro I volunteer. En Plan", genZ, "Formato Generación Z exacto");

        String toSanta = RescueProtocol.translateElf(genZ);
        assertEquals("Rakas Joulupukki I volunteer. Kiitos", toSanta, "Traducción GenZ -> Para Santa");
        assertTrue(RescueProtocol.isToSanta(toSanta), "Debe validarse como formato Para Santa");
    }

    public void testSantaToGenZTranslationPreservesRunId() {
        String fromSanta = RescueProtocol.wrapFromSanta("Accepted runId=123.");
        assertEquals("Hyvää joulua Accepted runId=123. Nähdään pian", fromSanta, "Formato De Santa exacto");

        String toBuscador = RescueProtocol.translateElf(fromSanta);
        assertEquals("Bro Accepted runId=123. En Plan", toBuscador, "Traducción De Santa -> GenZ");
        assertEquals(123L, RescueProtocol.extractRunId(toBuscador), "Debe preservarse íntegro el runId");
    }

    public void testInvalidFormatRejectedByElf() {
        assertTrue(RescueProtocol.translateElf("Hola Santa") == null, "Formato inválido debe devolver null");
        assertTrue(RescueProtocol.translateElf("bro minusculas en plan") == null, "Debe respetar mayúsculas exactas");
        assertTrue(RescueProtocol.translateElf("Hyvaa joulua sin tildes Nahdaan pian") == null, "Debe respetar tildes exactas");
        assertTrue(RescueProtocol.translateElf("HoHoHo!") == null, "HoHoHo! no pasa por el elfo");
    }

    public void testRudolphObjectiveCodec() {
        RescueObjective reindeer = new RescueObjective(RescueObjective.Kind.REINDEER, 4, new GridPosition(42, 17));
        String encoded = RescueProtocol.encodeObjective(reindeer);
        RescueObjective decoded = RescueProtocol.decodeObjective(encoded);

        assertEquals(RescueObjective.Kind.REINDEER, decoded.getKind(), "Kind debe ser REINDEER");
        assertEquals(4, decoded.getId(), "ID debe coincidir");
        assertEquals(new GridPosition(42, 17), decoded.getPosition(), "Coordenadas deben coincidir");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + " | esperado=" + expected + ", actual=" + actual);
        }
    }
}
