package io.github.sayanth_ranjith.hotshelf.cache;

import io.github.sayanth_ranjith.hotshelf.Cache;
import io.github.sayanth_ranjith.hotshelf.eviction.EvictionPolicy;
import io.github.sayanth_ranjith.hotshelf.eviction.NoEvictionPolicy;
import io.github.sayanth_ranjith.hotshelf.expiry.Ticker;
import io.github.sayanth_ranjith.hotshelf.stats.CacheStats;
import io.github.sayanth_ranjith.hotshelf.stats.StatsCounter;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Single-threaded {@link Cache} backed by a {@link HashMap}, optionally bounded. Not thread-safe: wrap it in a
 * {@link ConcurrentCache} to share it between threads.
 * <p>
 * When a new key would push the size past {@code maximumSize}, the entry named by the {@link EvictionPolicy} is
 * evicted first. The map and the policy always track the same keys.
 * <p>
 * Each value is stored with the time it was written, read from the injected {@link Ticker}. With a TTL, an entry
 * expires once {@code ttlNanos} have passed since that write. Expiry is lazy: an expired entry is removed when
 * {@link #get} finds it, so until then it still counts towards {@link #size()}.
 * <p>
 * Hits, misses and evictions are reported to the injected {@link StatsCounter}. An expired entry found by {@link #get}
 * counts as a miss and as an eviction.
 * <p>
 * Applications get caches from {@link io.github.sayanth_ranjith.hotshelf.Hotshelf#builder()} and code against the
 * {@link Cache} interface, not this class.
 */
public final class LocalCache<K, V> implements Cache<K, V> {

	/** {@code ttlNanos} value meaning "entries never expire". */
	public static final long NO_TTL = Long.MAX_VALUE;

	private final Map<K, CacheEntry<V>> entries = new HashMap<>();
	private final long maximumSize;
	private final EvictionPolicy<K> policy;
	private final long ttlNanos;
	private final Ticker ticker;
	private final StatsCounter stats;

	/** An unbounded cache. Nothing is ever evicted, so no keys are tracked. */
	public LocalCache() {
		this(Long.MAX_VALUE, new NoEvictionPolicy<>());
	}

	public LocalCache(long maximumSize, EvictionPolicy<K> policy) {
		this(maximumSize, policy, NO_TTL, Ticker.system());
	}

	/** A cache that does not record stats. */
	public LocalCache(long maximumSize, EvictionPolicy<K> policy, long ttlNanos, Ticker ticker) {
		this(maximumSize, policy, ttlNanos, ticker, StatsCounter.disabled());
	}

	/**
	 * @param ttlNanos how long an entry lives after it is written, or {@link #NO_TTL}
	 */
	public LocalCache(long maximumSize, EvictionPolicy<K> policy, long ttlNanos, Ticker ticker, StatsCounter stats) {
		if (maximumSize <= 0) {
			throw new IllegalArgumentException("maximumSize must be positive: " + maximumSize);
		}
		if (ttlNanos <= 0) {
			throw new IllegalArgumentException("ttlNanos must be positive: " + ttlNanos);
		}
		this.maximumSize = maximumSize;
		this.policy = Objects.requireNonNull(policy, "policy");
		this.ttlNanos = ttlNanos;
		this.ticker = Objects.requireNonNull(ticker, "ticker");
		this.stats = Objects.requireNonNull(stats, "stats");
	}

	@Override
	public Optional<V> get(K key) {
		Objects.requireNonNull(key, "key");
		CacheEntry<V> entry = entries.get(key);
		if (entry == null) {
			stats.recordMiss();
			return Optional.empty();
		}
		if (ttlNanos != NO_TTL && isExpired(entry, ticker.read())) {
			entries.remove(key);
			policy.recordRemoval(key);
			stats.recordEviction();
			stats.recordMiss();
			return Optional.empty();
		}
		policy.recordAccess(key);
		stats.recordHit();
		return Optional.of(entry.value());
	}

	@Override
	public void put(K key, V value) {
		Objects.requireNonNull(key, "key");
		Objects.requireNonNull(value, "value");
		CacheEntry<V> entry = new CacheEntry<>(value, ticker.read());
		if (entries.containsKey(key)) {
			entries.put(key, entry);
			policy.recordAccess(key);
			return;
		}
		if (entries.size() >= maximumSize) {
			evictOne();
		}
		entries.put(key, entry);
		policy.recordInsert(key);
	}

	@Override
	public void remove(K key) {
		Objects.requireNonNull(key, "key");
		if (entries.remove(key) != null) {
			policy.recordRemoval(key);
		}
	}

	@Override
	public void clear() {
		entries.clear();
		policy.clear();
	}

	@Override
	public int size() {
		return entries.size();
	}

	@Override
	public CacheStats stats() {
		return stats.snapshot();
	}

	// Subtract, never add: writeTime + ttl overflows when ttl is huge, and nanoTime itself may wrap.
	private boolean isExpired(CacheEntry<V> entry, long now) {
		return now - entry.writeTimeNanos() >= ttlNanos;
	}

	private void evictOne() {
		K victim = policy.victim()
				.orElseThrow(() -> new IllegalStateException("cache is full but the policy named no victim"));
		entries.remove(victim);
		policy.recordRemoval(victim);
		stats.recordEviction();
	}

}
