// SPDX-License-Identifier: Apache-2.0
package ai.tessary.prompts;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/**
 * In-process prompt cache. A fresh entry is served; a stale entry is served at once and refreshed in the background,
 * one refresh per key, all on one daemon thread; concurrent misses on one key share one load when they ask for the same
 * per-call retries and timeout. A write bumps its name's generation and a clear bumps the cache's epoch, so a load or
 * refresh that started before either stores nothing.
 */
final class PromptCache implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger("ai.tessary");
    static final long REFRESH_BACK_OFF_NANOS = TimeUnit.SECONDS.toNanos(5);

    private record Entry(Prompt prompt, long storedAt) {}

    private record Stamp(long epoch, long generation) {}

    private final LongSupplier clock;
    private final Executor refresher;
    private final @Nullable ExecutorService ownedRefresher;
    private final Object lock = new Object();
    private final Map<String, Entry> entries = new HashMap<>();
    private final Map<String, CompletableFuture<Prompt>> loading = new HashMap<>();
    // key -> token of the refresh in flight, so an old refresh never unmarks a newer one
    private final Map<String, Object> refreshing = new HashMap<>();
    private final Map<String, Long> generations = new HashMap<>();
    private long epoch;

    /** {@code clock} is a monotonic nanosecond clock; {@code refresher} runs background refreshes. */
    PromptCache(LongSupplier clock, @Nullable Executor refresher) {
        this.clock = clock;
        if (refresher == null) {
            ThreadPoolExecutor executor =
                    new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), runnable -> {
                        Thread thread = new Thread(runnable, "tessary-prompt-refresh");
                        thread.setDaemon(true);
                        return thread;
                    });
            executor.allowCoreThreadTimeOut(true);
            this.refresher = executor;
            this.ownedRefresher = executor;
        } else {
            this.refresher = refresher;
            this.ownedRefresher = null;
        }
    }

    /** Names cannot hold {@code |}, so a key's name is everything before the first one. */
    static String key(String name, @Nullable Integer version, @Nullable String label) {
        if (version != null) {
            return name + "|version:" + version;
        }
        return name + "|label:" + (label != null ? label : "production");
    }

    private static String nameOf(String key) {
        return key.substring(0, key.indexOf('|'));
    }

    private Stamp stamp(String key) {
        return new Stamp(epoch, generations.getOrDefault(nameOf(key), 0L));
    }

    private static String loadKey(String key, @Nullable String share) {
        // The suffix keeps the name prefix, so evictName still drops the load.
        return share == null ? key : key + "|" + share;
    }

    /**
     * {@code share} names the caller's per-call retries and timeout: a cold miss joins only a load started with the same
     * ones, so no caller waits on a load slower than it asked for.
     */
    Prompt get(String key, Duration ttl, Supplier<Prompt> loader, @Nullable String share) {
        return get(key, ttl, loader, loader, share);
    }

    /**
     * {@code reload} reloads a stale entry in the background; it should not retry, since one slow key would hold up
     * every other key's refresh on the single refresh thread.
     */
    Prompt get(String key, Duration ttl, Supplier<Prompt> loader, Supplier<Prompt> reload, @Nullable String share) {
        if (ttl.isZero()) {
            return loader.get();
        }
        long ttlNanos = saturatedNanos(ttl);
        Object token = new Object();
        Stamp stamp;
        Entry entry;
        String loadKey = loadKey(key, share);
        CompletableFuture<Prompt> load = null;
        boolean lead = false;
        boolean startRefresh = false;
        synchronized (lock) {
            stamp = stamp(key);
            entry = entries.get(key);
            if (entry == null) {
                load = loading.get(loadKey);
                if (load == null) {
                    lead = true;
                    load = new CompletableFuture<>();
                    loading.put(loadKey, load);
                }
            } else if (clock.getAsLong() - entry.storedAt() >= ttlNanos && !refreshing.containsKey(key)) {
                startRefresh = true;
                refreshing.put(key, token);
            }
        }
        if (entry != null) {
            if (startRefresh) {
                try {
                    refresher.execute(() -> refresh(key, reload, stamp, token, ttlNanos));
                } catch (RuntimeException e) {
                    synchronized (lock) {
                        refreshing.remove(key, token);
                    }
                }
            }
            return entry.prompt();
        }
        return lead ? lead(key, loadKey, load, stamp, loader) : join(load);
    }

    private Prompt lead(
            String key, String loadKey, CompletableFuture<Prompt> load, Stamp stamp, Supplier<Prompt> loader) {
        Prompt value;
        try {
            value = loader.get();
        } catch (RuntimeException | Error e) {
            synchronized (lock) {
                loading.remove(loadKey, load);
            }
            load.completeExceptionally(e);
            throw e;
        }
        synchronized (lock) {
            if (stamp(key).equals(stamp)) {
                entries.put(key, new Entry(value, clock.getAsLong()));
            }
            // A write or clear may have dropped this load and a newer one may hold the slot.
            loading.remove(loadKey, load);
        }
        load.complete(value);
        return value;
    }

    private static Prompt join(CompletableFuture<Prompt> load) {
        try {
            return load.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PromptTransportException("Interrupted while waiting for a prompt load", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new CompletionException(cause);
        }
    }

    private void refresh(String key, Supplier<Prompt> loader, Stamp stamp, Object token, long ttlNanos) {
        try {
            Prompt value = loader.get();
            synchronized (lock) {
                if (stamp(key).equals(stamp)) {
                    entries.put(key, new Entry(value, clock.getAsLong()));
                }
            }
        } catch (PromptNotFoundException e) {
            evict(key);
        } catch (RuntimeException e) {
            // A refresh never throws. The stale entry stays and is served as fresh for a short back-off, so a failing
            // server sees one refresh per key every few seconds rather than one per read.
            LOG.fine(() -> "refresh failed for " + key + ": " + e.getClass().getSimpleName());
            synchronized (lock) {
                Entry entry = entries.get(key);
                if (entry != null && stamp(key).equals(stamp)) {
                    long backOff = Math.min(ttlNanos, REFRESH_BACK_OFF_NANOS);
                    entries.put(key, new Entry(entry.prompt(), clock.getAsLong() - ttlNanos + backOff));
                }
            }
        } finally {
            synchronized (lock) {
                refreshing.remove(key, token);
            }
        }
    }

    /**
     * Drops one key after a 404. It leaves the name's generation alone, which only writes bump, so loads of the name's
     * other selectors still store their results.
     */
    void evict(String key) {
        synchronized (lock) {
            entries.remove(key);
        }
    }

    /**
     * Drops every entry, load and refresh mark for {@code name}, so nothing read before a write is served or stored
     * after it. Names cannot hold {@code |}, so {@code team/a} never matches {@code team/ab}.
     */
    void evictName(String name) {
        String prefix = name + "|";
        synchronized (lock) {
            generations.merge(name, 1L, Long::sum);
            entries.keySet().removeIf(k -> k.startsWith(prefix));
            loading.keySet().removeIf(k -> k.startsWith(prefix));
            refreshing.keySet().removeIf(k -> k.startsWith(prefix));
        }
    }

    /** Drops everything, and stops every load and refresh in flight from storing its value. */
    void clear() {
        synchronized (lock) {
            epoch++;
            entries.clear();
            loading.clear();
            refreshing.clear();
        }
    }

    int size() {
        synchronized (lock) {
            return entries.size();
        }
    }

    private static long saturatedNanos(Duration duration) {
        try {
            return duration.toNanos();
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    @Override
    public void close() {
        if (ownedRefresher != null) {
            ownedRefresher.shutdownNow();
        }
    }
}
