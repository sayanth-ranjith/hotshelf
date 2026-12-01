package io.github.sayanth_ranjith.hotshelf.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.github.sayanth_ranjith.hotshelf.expiry.FakeTicker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

/**
 * Lazy {@code expireAfterWrite} in {@link LocalCache}. Time is moved by a {@link FakeTicker}, so no test sleeps.
 */
class ExpiringLocalCacheTest {

	private static final Duration TTL = Duration.ofMinutes(10);
	private static final Duration ONE_NANO = Duration.ofNanos(1);

	private FakeTicker ticker;
	private InsertionOrderPolicy<String> policy;
	private LocalCache<String, String> cache;

	@BeforeEach
	void createCache() {
		ticker = new FakeTicker();
		policy = new InsertionOrderPolicy<>();
		cache = new LocalCache<>(100, policy, TTL.toNanos(), ticker);
	}

	// --- the boundary ---

	@Test
	void presentOneNanosecondBeforeTtl() {
		cache.put("a", "1");

		ticker.advance(TTL.minus(ONE_NANO));

		assertThat(cache.get("a")).contains("1");
	}

	@Test
	void absentAtExactlyTtl() {
		cache.put("a", "1");

		ticker.advance(TTL);

		assertThat(cache.get("a")).isEmpty();
	}

	@Test
	void overwriteResetsTheTtl() {
		cache.put("a", "1");
		ticker.advance(TTL.minus(ONE_NANO));

		cache.put("a", "2");
		ticker.advance(TTL.minus(ONE_NANO));

		assertThat(cache.get("a")).contains("2");
	}

	@Test
	void eachKeyExpiresOnItsOwnClock() {
		cache.put("old", "1");
		ticker.advance(Duration.ofMinutes(5));
		cache.put("new", "2");

		ticker.advance(Duration.ofMinutes(5));

		assertThat(cache.get("old")).isEmpty();
		assertThat(cache.get("new")).contains("2");
	}

	// --- cache and policy stay in sync ---

	@Test
	void expiredGetRemovesTheKeyFromThePolicyToo() {
		cache.put("a", "1");
		ticker.advance(TTL);

		cache.get("a");

		assertThat(policy.tracked()).isEmpty();
	}

	@Test
	void expiredGetDoesNotRecordAnAccess() {
		cache.put("a", "1");
		ticker.advance(TTL);

		cache.get("a");

		assertThat(policy.calls()).containsExactly("insert:a", "removal:a");
	}

	// --- size is an upper bound (lazy expiry) ---

	@Test
	void sizeCountsAnExpiredEntryUntilItIsRead() {
		cache.put("a", "1");
		ticker.advance(TTL);

		assertThat(cache.size()).isEqualTo(1);

		cache.get("a");

		assertThat(cache.size()).isZero();
	}

	// --- no TTL ---

	@Test
	void withoutTtlEntriesNeverExpire() {
		LocalCache<String, String> forever = new LocalCache<>(100, new InsertionOrderPolicy<>(), LocalCache.NO_TTL,
				ticker);
		forever.put("a", "1");

		ticker.advance(Duration.ofDays(365L * 100));

		assertThat(forever.get("a")).contains("1");
	}

	@Test
	void withoutTtlGetDoesNotReadTheTicker() {
		int[] reads = {0};
		LocalCache<String, String> forever = new LocalCache<>(100, new InsertionOrderPolicy<>(), LocalCache.NO_TTL,
				() -> {
					reads[0]++;
					return 0;
				});
		forever.put("a", "1");
		int readsAfterPut = reads[0];

		forever.get("a");

		assertThat(reads[0]).isEqualTo(readsAfterPut);
	}

	// --- constructor validation ---

	@ParameterizedTest
	@ValueSource(longs = {0, -1, Long.MIN_VALUE})
	void rejectsNonPositiveTtl(long ttlNanos) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new LocalCache<String, String>(100, new InsertionOrderPolicy<>(), ttlNanos, ticker));
	}

}
