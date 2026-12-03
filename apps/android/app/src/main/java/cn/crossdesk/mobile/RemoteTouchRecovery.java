package cn.crossdesk.mobile;

/** Pure recovery gate. It does not send input or infer capability from frame ACKs. */
final class RemoteTouchRecovery {
    private static final long MAX_SEQUENCE = 0xffff_ffffL;
    private boolean advertised;
    private boolean pending;
    private long cancelSequence;
    private long generation;

    synchronized void advertised(boolean supported) { advertised = supported; }
    synchronized boolean enabled() { return advertised && !pending; }
    synchronized boolean pending() { return pending; }
    synchronized long generation() { return generation; }

    /** Invalidate queued gesture work once; repeated failures must not send more cancels. */
    synchronized boolean begin() {
        if (pending) return false;
        pending = true;
        cancelSequence = 0;
        generation++;
        return true;
    }

    /** Register the actually sent cancel, never an unsent or invalid sequence. */
    synchronized void barrier(long sequence) {
        if (pending && cancelSequence == 0 && validSequence(sequence))
            cancelSequence = sequence;
    }

    /** Only the current cancel ACK can complete recovery, not an ordinary frame ACK. */
    synchronized boolean ack(long sequence, boolean accepted) {
        if (!pending || !validSequence(sequence) || cancelSequence == 0 || sequence != cancelSequence)
            return false;
        cancelSequence = 0;
        if (!accepted) return false;
        pending = false;
        return true;
    }

    private static boolean validSequence(long sequence) {
        return sequence > 0 && sequence <= MAX_SEQUENCE;
    }
}
