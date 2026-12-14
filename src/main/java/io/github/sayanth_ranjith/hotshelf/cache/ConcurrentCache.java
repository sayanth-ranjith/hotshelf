package io.github.sayanth_ranjith.hotshelf.cache;

import io.github.sayanth_ranjith.hotshelf.Cache;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * Decorator that makes any {@link Cache} safe to share between threads by running every call under one exclusive lock.
 * <p>
 * {@link #get} takes the same lock as {@link #put}: an LRU read moves the key in the access order, and an expired read
 * removes the entry, so reads are writes too.
 * <p>
 * Each call is atomic, but a sequence of calls is not: another thread can run between a {@code get} and a {@code put}.
 * The delegate must not be used directly once it is wrapped, because such calls skip the lock.
 */
public final class ConcurrentCache<K, V> implements Cache<K, V> {

	private final ReentrantLock lock = new ReentrantLock();

	/** Guarded by {@link #lock}, including everything it owns: the map and the eviction policy. */
	private final Cache<K, V> delegate;

	public ConcurrentCache(Cache<K, V> delegate) {
		this.delegate = Objects.requireNonNull(delegate, "delegate");
	}

	@Override
	public Optional<V> get(K key) {
		lock.lock();
		try {
			return delegate.get(key);
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * Loads under the lock, so concurrent misses can't load the same key twice. The price: while one loader runs,
	 * every other call on this cache waits, whatever its key.
	 */
	@Override
	public V get(K key, Function<? super K, ? extends V> loader) {
		lock.lock();
		try {
			return delegate.get(key, loader);
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public void put(K key, V value) {
		lock.lock();
		try {
			delegate.put(key, value);
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public void remove(K key) {
		lock.lock();
		try {
			delegate.remove(key);
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public void clear() {
		lock.lock();
		try {
			delegate.clear();
		}
		finally {
			lock.unlock();
		}
	}

	@Override
	public int size() {
		lock.lock();
		try {
			return delegate.size();
		}
		finally {
			lock.unlock();
		}
	}

}
