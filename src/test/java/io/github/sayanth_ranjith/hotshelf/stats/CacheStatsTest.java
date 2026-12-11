package io.github.sayanth_ranjith.hotshelf.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import org.junit.jupiter.api.Test;

class CacheStatsTest {

	@Test
	void requestCountIsHitsPlusMisses() {
		assertThat(new CacheStats(3, 1, 7).requestCount()).isEqualTo(4);
	}

	@Test
	void hitRateIsHitsOverRequests() {
		assertThat(new CacheStats(3, 1, 0).hitRate()).isEqualTo(0.75);
		assertThat(new CacheStats(0, 5, 0).hitRate()).isZero();
	}

	@Test
	void hitRateIsOneWhenThereAreNoRequests() {
		assertThat(new CacheStats(0, 0, 0).hitRate()).isEqualTo(1.0);
	}

	@Test
	void minusGivesTheActivityBetweenTwoSnapshots() {
		CacheStats earlier = new CacheStats(10, 5, 2);
		CacheStats later = new CacheStats(18, 7, 3);

		assertThat(later.minus(earlier)).isEqualTo(new CacheStats(8, 2, 1));
	}

	@Test
	void minusRejectsSnapshotsInTheWrongOrder() {
		CacheStats earlier = new CacheStats(10, 5, 2);
		CacheStats later = new CacheStats(18, 7, 3);

		assertThatIllegalArgumentException().isThrownBy(() -> earlier.minus(later));
	}

	@Test
	void minusRejectsNull() {
		assertThatNullPointerException().isThrownBy(() -> new CacheStats(0, 0, 0).minus(null)).withMessage("earlier");
	}

	@Test
	void rejectsNegativeCounts() {
		assertThatIllegalArgumentException().isThrownBy(() -> new CacheStats(-1, 0, 0));
		assertThatIllegalArgumentException().isThrownBy(() -> new CacheStats(0, -1, 0));
		assertThatIllegalArgumentException().isThrownBy(() -> new CacheStats(0, 0, -1));
	}

}
