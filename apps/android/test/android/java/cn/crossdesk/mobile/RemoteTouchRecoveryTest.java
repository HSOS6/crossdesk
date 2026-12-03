package cn.crossdesk.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

public class RemoteTouchRecoveryTest {
    @Test public void capabilityAndRecoveryAreIndependent() {
        RemoteTouchRecovery state = new RemoteTouchRecovery();
        assertFalse(state.enabled());
        assertFalse(state.pending());
        assertEquals(0L, state.generation());
        state.advertised(true);
        assertTrue(state.enabled());
        assertTrue(state.begin());
        state.advertised(false);
        state.advertised(true);
        assertTrue(state.pending());
        assertFalse(state.enabled());
        state.barrier(7);
        assertTrue(state.ack(7, true));
        assertFalse(state.pending());
        assertTrue(state.enabled());
    }

    @Test public void onlyMatchingBarrierSuccessRestoresGate() {
        RemoteTouchRecovery state = new RemoteTouchRecovery();
        state.advertised(true);
        assertTrue(state.begin());
        assertFalse(state.ack(10, true)); // No cancel has been sent.
        state.barrier(10);
        assertFalse(state.ack(9, true));
        assertFalse(state.ack(11, true));
        assertTrue(state.pending());
        assertFalse(state.enabled());
        state.barrier(11); // Must not replace the outstanding barrier.
        assertTrue(state.ack(10, true));
        assertFalse(state.ack(10, true)); // Duplicate ACK cannot complete twice.
        assertTrue(state.enabled());
    }

    @Test public void rejectedBarrierRemainsPausedWithoutAutomaticRetry() {
        RemoteTouchRecovery state = new RemoteTouchRecovery();
        state.advertised(true);
        assertTrue(state.begin());
        long generation = state.generation();
        state.barrier(21);
        assertFalse(state.ack(21, false));
        assertFalse(state.begin());
        assertEquals(generation, state.generation());
        assertFalse(state.ack(21, true)); // A late success cannot revive the cleared barrier.
        state.advertised(true);
        assertTrue(state.pending());
        assertFalse(state.enabled());
    }

    @Test public void recoveryDoesNotInventMissingCapability() {
        RemoteTouchRecovery state = new RemoteTouchRecovery();
        assertTrue(state.begin());
        state.barrier(1);
        assertTrue(state.ack(1, true));
        assertFalse(state.pending());
        assertFalse(state.enabled());
        state.advertised(true);
        assertTrue(state.enabled());
        state.advertised(false);
        assertFalse(state.enabled());
    }

    @Test public void invalidSequencesCannotRegisterOrAcknowledgeBarrier() {
        RemoteTouchRecovery state = new RemoteTouchRecovery();
        state.begin();
        for (long invalid : new long[]{-1, 0, 0x1_0000_0000L, Long.MAX_VALUE}) {
            state.barrier(invalid);
            assertFalse(state.ack(invalid, true));
        }
        state.barrier(0xffff_ffffL);
        assertFalse(state.ack(0, true));
        assertTrue(state.ack(0xffff_ffffL, true));
    }

    @Test public void generationInvalidatesQueuedOldGestureEvenAfterRecovery() {
        RemoteTouchRecovery state = new RemoteTouchRecovery();
        state.advertised(true);
        long queuedGeneration = state.generation();
        state.barrier(1); // Not pending: cannot pre-register a barrier.
        assertTrue(state.begin());
        assertEquals(queuedGeneration + 1, state.generation());
        assertFalse(state.begin());
        assertFalse(state.ack(1, true));
        state.barrier(2);
        assertTrue(state.ack(2, true));
        assertTrue(state.enabled());
        assertFalse(queuedGeneration == state.generation());
        long recoveredGeneration = state.generation();
        assertTrue(state.begin());
        assertEquals(recoveredGeneration + 1, state.generation());
        state.barrier(3);
        assertFalse(state.ack(2, true)); // Success from an earlier recovery.
        assertTrue(state.pending());
        assertTrue(state.ack(3, true));
    }
}
