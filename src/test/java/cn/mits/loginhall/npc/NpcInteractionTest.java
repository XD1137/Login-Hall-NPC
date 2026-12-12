package cn.mits.loginhall.npc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NpcInteractionTest {

    @Test
    void acceptsHostAndPortTargets() {
        assertTrue(NpcInteractionTargets.validTransferTarget("127.0.0.1:25565"));
        assertTrue(NpcInteractionTargets.validTransferTarget("play.example.net:25566"));
        assertTrue(NpcInteractionTargets.validTransferTarget("[::1]:25565"));
    }

    @Test
    void rejectsMalformedTransferTargets() {
        assertFalse(NpcInteractionTargets.validTransferTarget(""));
        assertFalse(NpcInteractionTargets.validTransferTarget("localhost"));
        assertFalse(NpcInteractionTargets.validTransferTarget("host:0"));
        assertFalse(NpcInteractionTargets.validTransferTarget("host:65536"));
        assertFalse(NpcInteractionTargets.validTransferTarget("host:abc"));
        assertFalse(NpcInteractionTargets.validTransferTarget("host:25565/path"));
        assertFalse(NpcInteractionTargets.validTransferTarget("host name:25565"));
    }
}
