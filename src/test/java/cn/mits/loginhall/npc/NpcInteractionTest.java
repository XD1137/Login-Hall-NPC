package cn.mits.loginhall.npc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NpcInteractionTest {

    @Test
    void acceptsHostAndPortTargets() {
        assertTrue(NpcInteractionTargets.validTransferTarget("127.0.0.1:25565"));
        assertTrue(NpcExtension.validTransferTarget("play.example.net:25566"));
        assertTrue(NpcExtension.validTransferTarget("[::1]:25565"));
    }

    @Test
    void rejectsMalformedTransferTargets() {
        assertFalse(NpcExtension.validTransferTarget(""));
        assertFalse(NpcExtension.validTransferTarget("localhost"));
        assertFalse(NpcExtension.validTransferTarget("host:0"));
        assertFalse(NpcExtension.validTransferTarget("host:65536"));
        assertFalse(NpcExtension.validTransferTarget("host:abc"));
        assertFalse(NpcExtension.validTransferTarget("host:25565/path"));
        assertFalse(NpcExtension.validTransferTarget("host name:25565"));
    }
}
