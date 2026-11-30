// SPDX-License-Identifier: Apache-2.0
package ai.tessary.internal;

import ai.tessary.FlushResult;

/** Counts spans handed to Tessary and what became of them, for {@link FlushResult}. Not part of the public API. */
public final class DeliveryCounter {

    private long submitted;
    private long exported;
    private long failed;
    private long dropped;
    private long reportedExported;
    private long reportedFailed;
    private long reportedDropped;

    public synchronized void submitted() {
        submitted++;
    }

    public synchronized void finished(long count, boolean ok) {
        if (ok) {
            exported += count;
        } else {
            failed += count;
        }
    }

    public synchronized long snapshot() {
        return submitted;
    }

    /**
     * What is outstanding right now, without closing a flush window: for a flush that gave up before it could start.
     */
    public synchronized FlushResult peek(boolean timedOut) {
        return new FlushResult(0, 0, 0, Math.max(0, submitted - exported - failed - dropped), timedOut);
    }

    /**
     * {@code snapshot} is the submitted count taken before the flush started. After a complete flush, anything
     * submitted by then that never reached the exporter was dropped by a full queue; spans submitted later may still be
     * queued and stay pending.
     */
    public synchronized FlushResult report(long snapshot, boolean complete, boolean timedOut) {
        if (complete) {
            dropped += Math.max(0, snapshot - exported - failed - dropped);
        }
        FlushResult result = new FlushResult(
                exported - reportedExported,
                failed - reportedFailed,
                dropped - reportedDropped,
                Math.max(0, submitted - exported - failed - dropped),
                timedOut);
        reportedExported = exported;
        reportedFailed = failed;
        reportedDropped = dropped;
        return result;
    }
}
