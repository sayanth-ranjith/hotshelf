package io.github.sayanth_ranjith.hotshelf.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import io.github.sayanth_ranjith.hotshelf.Cache;
import io.github.sayanth_ranjith.hotshelf.CacheContractTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * {@link ConcurrentCache} honours the full contract, and every operation takes the lock.
 */
class ConcurrentCacheTest extends CacheContractTest {

	private enum Operation {

		GET(cache -> cache.get("a")),
		GET_LOADING(cache -> cache.get("a", key -> "loaded")),
		PUT(cache -> cache.put("c", "3")),
		REMOVE(cache -> cache.remove("a")),
		CLEAR(Cache::clear),
		SIZE(Cache::size);

		private final Consumer<Cache<String, String>> call;

		Operation(Consumer<Cache<String, String>> call) {
			this.call = call;
		}

	}

	@Override
	protected Cache<String, String> newCache() {
		return new ConcurrentCache<>(new LocalCache<>());
	}

	@Test
	void rejectsNullDelegate() {
		assertThatNullPointerException().isThrownBy(() -> new ConcurrentCache<>(null)).withMessage("delegate");
	}

	/** The interleaving from {@link LocalCacheRaceTest}, now impossible: the second thread has to wait. */
	@ParameterizedTest
	@EnumSource(Operation.class)
	@Timeout(30)
	void everyOperationWaitsForAPutInProgress(Operation operation) throws Exception {
		PausingPolicy<String> policy = new PausingPolicy<>();
		Cache<String, String> cache = new ConcurrentCache<>(new LocalCache<>(1, policy));
		cache.put("a", "1");
		CompletableFuture<Void> put = CompletableFuture.runAsync(() -> cache.put("b", "2"));
		policy.awaitPaused();

		Thread second = Thread.ofPlatform().daemon().start(() -> operation.call.accept(cache));
		Thread.State state = awaitWaitingOrTerminated(second);
		policy.resume();
		put.get(10, TimeUnit.SECONDS);
		second.join();

		assertThat(state).as("second thread while the put is in progress").isEqualTo(Thread.State.WAITING);
		assertThat(cache.size()).isLessThanOrEqualTo(1);
	}

	@Test
	void lockIsReleasedWhenAnOperationThrows() throws Exception {
		Cache<String, String> cache = newCache();

		assertThatNullPointerException().isThrownBy(() -> cache.get(null));
		assertThatNullPointerException().isThrownBy(() -> cache.put("k", null));
		assertThatNullPointerException().isThrownBy(() -> cache.remove(null));
		assertThatIllegalStateException().isThrownBy(() -> cache.get("k", key -> {
			throw new IllegalStateException("loader failed");
		}));

		// Must be another thread: the lock is reentrant, so this one could get in even if the lock had leaked.
		assertThat(CompletableFuture.supplyAsync(cache::size).get(10, TimeUnit.SECONDS)).isZero();
	}

	private static Thread.State awaitWaitingOrTerminated(Thread thread) {
		Thread.State state = thread.getState();
		while (state != Thread.State.WAITING && state != Thread.State.TERMINATED) {
			Thread.onSpinWait();
			state = thread.getState();
		}
		return state;
	}

}
