// SPDX-License-Identifier: Apache-2.0
package ai.tessary;

/**
 * What happened to the spans handed to Tessary since the previous flush.
 *
 * @param exported spans the server accepted
 * @param failed spans in batches the server refused or that could not be sent
 * @param dropped spans the queue discarded because it was full
 * @param pending spans still queued when the flush returned
 * @param timedOut whether the flush stopped waiting at its deadline
 */
public record FlushResult(long exported, long failed, long dropped, long pending, boolean timedOut) {

    /** Every span handed over since the previous flush reached the server. */
    public boolean ok() {
        return !timedOut && failed == 0 && dropped == 0 && pending == 0;
    }
}
