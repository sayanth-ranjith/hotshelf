package io.github.sayanth_ranjith.hotshelf;

import io.github.sayanth_ranjith.hotshelf.cache.ConcurrentCache;
import io.github.sayanth_ranjith.hotshelf.cache.LocalCache;
import io.github.sayanth_ranjith.hotshelf.eviction.EvictionPolicyFactory;
import io.github.sayanth_ranjith.hotshelf.eviction.EvictionPolicyType;
import io.github.sayanth_ranjith.hotshelf.eviction.NoEvictionPolicy;
import io.github.sayanth_ranjith.hotshelf.expiry.Ticker;
import io.github.sayanth_ranjith.hotshelf.stats.StatsCounter;

import java.time.Duration;
import java.util.Objects;

/**
 * Configures and creates a {@link Cache}. Get one from {@link Hotshelf#builder()}.
 * <p>
 * With no options set, {@link #build()} returns an unbounded cache. Setting {@link #maximumSize} bounds it, and the
 * eviction policy defaults to {@link EvictionPolicyType#LRU}. Entries never expire unless {@link #expireAfterWrite}
 * is set. Size and TTL are independent limits: use either, both or neither.
 * Stats are off unless {@link #recordStats} is called.
 * <p>
 * Every cache it builds is thread-safe. The builder itself is not.
 * <p>
 * A builder can be reused: every {@link #build()} returns a new, independent cache.
 *
 * @param <K> the key type
 * @param <V> the value type
 */
public final class HotshelfBuilder<K, V> {

	private static final long NOT_SET = 0;
	private static final Duration MAX_NANOS = Duration.ofNanos(Long.MAX_VALUE);

	private long maximumSize = NOT_SET;
	private EvictionPolicyType evictionPolicy;
	private long ttlNanos = LocalCache.NO_TTL;
	private Ticker ticker = Ticker.system();
	private boolean recordStats;

	HotshelfBuilder() {
	}

	/**
	 * Bounds the cache to at most {@code maximumSize} entries. Adding a new key to a full cache evicts one entry first.
	 *
	 * @throws IllegalArgumentException if {@code maximumSize} is zero or negative
	 */
	public HotshelfBuilder<K, V> maximumSize(long maximumSize) {
		if (maximumSize <= 0) {
			throw new IllegalArgumentException("maximumSize must be positive: " + maximumSize);
		}
		this.maximumSize = maximumSize;
		return this;
	}

	/**
	 * Chooses which entry is evicted when the cache is full. Requires {@link #maximumSize}.
	 *
	 * @throws NullPointerException if {@code evictionPolicy} is null
	 */
	public HotshelfBuilder<K, V> evictionPolicy(EvictionPolicyType evictionPolicy) {
		this.evictionPolicy = Objects.requireNonNull(evictionPolicy, "evictionPolicy");
		return this;
	}

	/**
	 * Expires each entry once {@code duration} has passed since it was last written. Expiry is lazy: an expired entry
	 * is removed when it is next read. A duration too large to count in nanoseconds (about 292 years) means
	 * "never expires".
	 *
	 * @throws NullPointerException     if {@code duration} is null
	 * @throws IllegalArgumentException if {@code duration} is zero or negative
	 */
	public HotshelfBuilder<K, V> expireAfterWrite(Duration duration) {
		Objects.requireNonNull(duration, "duration");
		if (duration.isZero() || duration.isNegative()) {
			throw new IllegalArgumentException("expireAfterWrite must be positive: " + duration);
		}
		// Duration.toNanos() throws above Long.MAX_VALUE nanos, so clamp first.
		this.ttlNanos = duration.compareTo(MAX_NANOS) >= 0 ? LocalCache.NO_TTL : duration.toNanos();
		return this;
	}

	/**
	 * Sets the source of time used for expiry. Defaults to {@link Ticker#system()}. Tests can pass a fake ticker and
	 * move time by hand instead of sleeping. If the cache is shared between threads, the ticker must be thread-safe.
	 *
	 * @throws NullPointerException if {@code ticker} is null
	 */
	public HotshelfBuilder<K, V> ticker(Ticker ticker) {
		this.ticker = Objects.requireNonNull(ticker, "ticker");
		return this;
	}

	/**
	 * Counts hits, misses and evictions, readable through {@link Cache#stats()}. Off by default, because counting adds a
	 * little work to every read. Each cache built gets its own counts.
	 */
	public HotshelfBuilder<K, V> recordStats() {
		this.recordStats = true;
		return this;
	}

	/**
	 * Creates a new thread-safe cache with the options set so far.
	 *
	 * @throws IllegalStateException if an eviction policy was set without a maximum size
	 */
	public Cache<K, V> build() {
		return new ConcurrentCache<>(buildLocalCache());
	}

	private LocalCache<K, V> buildLocalCache() {
		StatsCounter stats = recordStats ? StatsCounter.concurrent() : StatsCounter.disabled();
		if (maximumSize == NOT_SET) {
			if (evictionPolicy != null) {
				throw new IllegalStateException("evictionPolicy requires maximumSize: an unbounded cache never evicts");
			}
			return new LocalCache<>(Long.MAX_VALUE, new NoEvictionPolicy<>(), ttlNanos, ticker, stats);
		}
		EvictionPolicyType type = evictionPolicy != null ? evictionPolicy : EvictionPolicyType.LRU;
		return new LocalCache<>(maximumSize, EvictionPolicyFactory.create(type), ttlNanos, ticker, stats);
	}

}
