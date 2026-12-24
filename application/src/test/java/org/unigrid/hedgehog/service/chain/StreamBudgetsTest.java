/*
    Unigrid Hedgehog
    Copyright © 2021-2026 Stiftelsen The Unigrid Foundation

    Stiftelsen The Unigrid Foundation (org. nr: 802482-2408)

    This program is free software: you can redistribute it and/or modify it under the terms of the
    addended GNU Affero General Public License as published by the The Unigrid Foundation and
    the Free Software Foundation, version 3 of the License (see COPYING and COPYING.addendum).

    This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
    even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
    GNU Affero General Public License and the addendum for more details.

    You should have received an addended copy of the GNU Affero General Public License with this program.
    If not, see <http://www.gnu.org/licenses/> and <https://github.com/unigrid-project/hedgehog>.
 */

package org.unigrid.hedgehog.service.chain;

import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.SneakyThrows;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.RandomDistribution;
import net.jqwik.api.Tuple;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import org.unigrid.hedgehog.service.chain.StreamBudgets.Kind;

public class StreamBudgetsTest {
	private static final long SECOND = 1000;
	private static final int STREAMS = 10_000;
	private static final int THREADS = 8;
	private static final int ROUNDS = 50;
	private static final int TIMEOUT_SECONDS = 30;

	private final AtomicLong clock = new AtomicLong(5 * SECOND);
	private final StreamBudgets budgets = new StreamBudgets(clock::get);

	/* Garbage to collect, kept in a field so that the allocation is not optimised away */
	private volatile byte[] pressure;

	/* What one of two streams asks for once the clock has moved by the step */
	private record Request(int stream, Kind kind, int units, long step) { }

	private static Arbitrary<Integer> units(final Kind kind) {
		final int limit = kind.getPerSecond();

		return Arbitraries.frequencyOf(Tuple.of(3, Arbitraries.of(0, 1, limit / 2, limit - 1, limit)),
			Tuple.of(3, Arbitraries.integers().between(-5, limit + 1)),
			Tuple.of(1, Arbitraries.of(-limit, Integer.MIN_VALUE, limit + 1, Integer.MAX_VALUE)));
	}

	/* Two kinds at a time, so that a stream asks for each of them often */
	@Provide
	public Arbitrary<List<Request>> requests() {
		final Arbitrary<Integer> streams = Arbitraries.integers().between(0, 1);
		final Arbitrary<Long> steps = Arbitraries.frequencyOf(Tuple.of(3, Arbitraries.just(0L)),
			Tuple.of(4, Arbitraries.of(1L, -1L, SECOND - 1, 1 - SECOND, SECOND, -SECOND)),
			Tuple.of(2, Arbitraries.longs().between(-5 * SECOND, 5 * SECOND)));

		return Arbitraries.of(Kind.class).list().ofSize(2).flatMap(kinds -> Arbitraries.of(kinds)
			.flatMap(kind -> Combinators.combine(streams, units(kind), steps)
				.as((stream, units, step) -> new Request(stream, kind, units, step)))
			.list().ofMinSize(1).ofMaxSize(80).withSizeDistribution(RandomDistribution.uniform()));
	}

	private record Taken(long at, int units) { }

	/* What a stream was given of one kind since a window opened for certain, as one does with a request that comes a
	   second or more after the one before. Since then the stream may have one budget, and another for each second that
	   the clock moved forward, however often it went back. It may be refused only what does not fit with what it was
	   given in the last second, and what it was given before the clock went back counts as given where the clock now
	   stands. */
	private static final class Account {
		private long forwardAtOpening;
		private long given;
		private long askedAt = Long.MAX_VALUE;
		private List<Taken> lately = List.of();

		Account(final long forward) {
			forwardAtOpening = forward;
		}

		private void moveTo(final long now, final long forward) {
			if (askedAt <= now - SECOND) {
				forwardAtOpening = forward;
				given = 0;
			}

			askedAt = now;
			lately = lately.stream().filter(taken -> taken.at() > now - SECOND)
				.map(taken -> new Taken(Math.min(taken.at(), now), taken.units())).collect(Collectors.toList());
		}

		private void judge(final Request request, final long now, final long forward, final boolean isAdmitted) {
			final int limit = request.kind().getPerSecond();

			moveTo(now, forward);

			if (request.units() < 0 || request.units() > limit) {
				assertThat(isAdmitted, is(false));
			} else if (request.units() <= limit - lately.stream().mapToLong(Taken::units).sum()) {
				assertThat(isAdmitted, is(true));
			}

			if (isAdmitted) {
				given += request.units();
				lately.add(new Taken(now, request.units()));
			}

			assertThat(given, lessThanOrEqualTo(limit * (1 + (forward - forwardAtOpening) / SECOND)));
		}
	}

	@Property
	public void givesOneBudgetForEverySecondThatTheClockMovesForwardHoweverItSteps(
		@ForAll("requests") List<Request> requests) {

		final AtomicLong now = new AtomicLong(5 * SECOND);
		final StreamBudgets stepped = new StreamBudgets(now::get);
		final List<EmbeddedChannel> streams = List.of(new EmbeddedChannel(), new EmbeddedChannel());
		final Map<Integer, Long> forwardAtFirst = new HashMap<>();
		final Map<List<?>, Account> accounts = new HashMap<>();
		long forward = 0;

		for (final Request request : requests) {
			now.addAndGet(request.step());
			forward += Math.max(0, request.step());
			forwardAtFirst.putIfAbsent(request.stream(), forward);

			final boolean isAdmitted = stepped.take(streams.get(request.stream()), request.kind(), request.units());

			accounts.computeIfAbsent(List.of(request.stream(), request.kind()), asked ->
				new Account(forwardAtFirst.get(request.stream()))).judge(request, now.get(), forward, isAdmitted);
		}
	}

	@Example
	public void admitsARequestThatFillsTheBudgetExactlyAndNothingMoreUntilTheNextSecond() {
		final EmbeddedChannel stream = new EmbeddedChannel();

		assertThat(budgets.take(stream, Kind.JOINS, Kind.JOINS.getPerSecond()), is(true));
		assertThat(budgets.take(stream, Kind.JOINS, 1), is(false));

		clock.addAndGet(SECOND - 1);
		assertThat(budgets.take(stream, Kind.JOINS, 1), is(false));

		clock.addAndGet(1);
		assertThat(budgets.take(stream, Kind.JOINS, Kind.JOINS.getPerSecond()), is(true));
	}

	@Example
	public void admitsEveryKindUpToItsLimitExactly() {
		for (final Kind kind : Kind.values()) {
			final EmbeddedChannel stream = new EmbeddedChannel();
			final EmbeddedChannel greedy = new EmbeddedChannel();

			assertThat(budgets.take(stream, kind, kind.getPerSecond() - 1), is(true));
			assertThat(budgets.take(stream, kind, 1), is(true));
			assertThat(budgets.take(stream, kind, 1), is(false));

			assertThat(budgets.take(greedy, kind, kind.getPerSecond() + 1), is(false));
			assertThat(budgets.take(greedy, kind, kind.getPerSecond()), is(true));
		}
	}

	@Example
	public void opensAWindowWithTheFirstRequestAndClosesItAWholeSecondLater() {
		final EmbeddedChannel stream = new EmbeddedChannel();

		clock.set(5 * SECOND + 500);
		assertThat(budgets.take(stream, Kind.JOINS, Kind.JOINS.getPerSecond()), is(true));

		clock.set(6 * SECOND + 499);
		assertThat(budgets.take(stream, Kind.JOINS, 1), is(false));

		clock.set(6 * SECOND + 500);
		assertThat(budgets.take(stream, Kind.JOINS, Kind.JOINS.getPerSecond()), is(true));
		assertThat(budgets.take(stream, Kind.JOINS, 1), is(false));
	}

	@Example
	public void givesNoSecondBudgetToRequestsOnBothSidesOfAWholeSecond() {
		final EmbeddedChannel stream = new EmbeddedChannel();

		clock.set(6 * SECOND - 1);
		assertThat(budgets.take(stream, Kind.JOINS, Kind.JOINS.getPerSecond()), is(true));

		clock.set(6 * SECOND);
		assertThat(budgets.take(stream, Kind.JOINS, 1), is(false));
	}

	@Example
	public void keepsAStreamWaitingNoMoreThanASecondWhenTheClockStepsFarBack() {
		final EmbeddedChannel stream = new EmbeddedChannel();

		assertThat(budgets.take(stream, Kind.JOINS, Kind.JOINS.getPerSecond()), is(true));

		clock.addAndGet(-3_600 * SECOND);
		assertThat(budgets.take(stream, Kind.JOINS, 1), is(false));

		clock.addAndGet(SECOND - 1);
		assertThat(budgets.take(stream, Kind.JOINS, 1), is(false));

		clock.addAndGet(1);
		assertThat(budgets.take(stream, Kind.JOINS, Kind.JOINS.getPerSecond()), is(true));
	}

	@Example
	public void admitsNoCountThatWouldOverflowWhatWasUsed() {
		for (final Kind kind : Kind.values()) {
			final EmbeddedChannel stream = new EmbeddedChannel();

			assertThat(budgets.take(stream, kind, 1), is(true));
			assertThat(budgets.take(stream, kind, Integer.MAX_VALUE), is(false));
			assertThat(budgets.take(stream, kind, kind.getPerSecond() - 1), is(true));
			assertThat(budgets.take(stream, kind, 1), is(false));
		}
	}

	@Example
	public void takesNothingForNoStream() {
		final EmbeddedChannel stream = new EmbeddedChannel();

		assertThat(budgets.take(null, Kind.JOINS, 1), is(false));
		assertThat(budgets.take(null, Kind.JOINS, 0), is(false));
		assertThat(budgets.take(stream, Kind.JOINS, Kind.JOINS.getPerSecond()), is(true));
	}

	@Example
	public void holdsOnToNoStreamThatIsGone() {
		final List<WeakReference<EmbeddedChannel>> gone = IntStream.range(0, STREAMS).mapToObj(number -> {
			final EmbeddedChannel stream = new EmbeddedChannel();

			assertThat(budgets.take(stream, Kind.ENTRIES, 1), is(true));
			stream.close();
			return new WeakReference<>(stream);
		}).toList();

		final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);

		while (gone.stream().anyMatch(stream -> stream.get() != null) && System.nanoTime() < deadline) {
			pressure = new byte[1 << 20];
			System.gc();
		}

		assertThat(gone.stream().filter(stream -> stream.get() != null).count(), is(0L));
	}

	@Example @SneakyThrows
	public void admitsExactlyTheLimitToThreadsThatTakeFromOneStreamAtOnce() {
		final ExecutorService threads = Executors.newFixedThreadPool(THREADS);

		try {
			for (int round = 0; round < ROUNDS; round++) {
				final EmbeddedChannel stream = new EmbeddedChannel();
				final CountDownLatch go = new CountDownLatch(1);
				final List<Future<Long>> taken = new ArrayList<>();

				for (int thread = 0; thread < THREADS; thread++) {
					taken.add(threads.submit(() -> {
						assertThat(go.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), is(true));
						return IntStream.range(0, 2 * Kind.ENTRIES.getPerSecond() / THREADS)
							.filter(attempt -> budgets.take(stream, Kind.ENTRIES, 1)).count();
					}));
				}

				go.countDown();

				long total = 0;

				for (final Future<Long> share : taken) {
					total += share.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
				}

				assertThat(total, is((long) Kind.ENTRIES.getPerSecond()));
			}
		} finally {
			threads.shutdownNow();
		}
	}
}