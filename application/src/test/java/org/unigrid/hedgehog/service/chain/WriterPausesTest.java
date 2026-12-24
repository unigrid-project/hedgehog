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

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;
import lombok.SneakyThrows;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.From;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.RandomDistribution;
import net.jqwik.api.Tuple;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import org.unigrid.hedgehog.model.network.packet.EntryRefused;
import org.unigrid.hedgehog.proxy.chain.Admission;
import org.unigrid.hedgehog.proxy.chain.ChainId;
import org.unigrid.hedgehog.proxy.chain.WriterId;

public class WriterPausesTest {
	private static final int BOUND = 1_024;
	private static final int DISTINCT = 2_000;
	private static final int A_FEW = 10;
	private static final int THREADS = 8;
	private static final int ROUNDS = 300;
	private static final int TIMEOUT_SECONDS = 30;

	/* One writer on one chain */
	private record Pair(ChainId chainId, WriterId writer) { }

	/* Each writer is on two chains, and its two pairs follow each other */
	private static final List<Pair> PAIRS = IntStream.range(0, DISTINCT).mapToObj(number ->
		new Pair(chain(number % 2), ChainFleet.writer(number / 2))).toList();

	/* A member refuses an entry of the pair with that number, or the writer of the pair resumes */
	private record Step(boolean isResume, int pair, long seq) {
		private void takeOn(final WriterPauses pauses) {
			if (isResume) {
				pauses.resume(PAIRS.get(pair).chainId(), PAIRS.get(pair).writer());
			} else {
				pause(pauses, pair, seq);
			}
		}
	}

	/* The numbers are close together for the most part, so that a repeated refusal is lower, higher or the same */
	private static Arbitrary<Step> steps(final Arbitrary<Integer> pairs) {
		return Combinators.combine(Arbitraries.frequency(Tuple.of(1, true), Tuple.of(6, false)), pairs,
			Arbitraries.frequencyOf(Tuple.of(4, Arbitraries.longs().between(0, 9)),
				Tuple.of(1, Arbitraries.longs().greaterOrEqual(0)))).as(Step::new);
	}

	@Provide
	public Arbitrary<Step> stepsOfAFewPairs() {
		return steps(Arbitraries.integers().between(0, A_FEW - 1));
	}

	/* The pairs paused first, which are the next to go, and those that come when the table is full */
	@Provide
	public Arbitrary<List<Step>> stepsAroundTheBound() {
		return steps(Arbitraries.frequencyOf(Tuple.of(4, Arbitraries.integers().between(0, 9)),
			Tuple.of(1, Arbitraries.integers().between(10, BOUND - 5)),
			Tuple.of(4, Arbitraries.integers().between(BOUND - 4, BOUND + 20)))).list().ofMinSize(1).ofMaxSize(40)
			.withSizeDistribution(RandomDistribution.uniform());
	}

	private static ChainId chain(final int number) {
		return new ChainId(ByteBuffer.allocate(ChainId.SIZE).putInt(number).array());
	}

	private static void pause(final WriterPauses pauses, final int pair, final long seq) {
		pauses.pause(EntryRefused.builder().chainId(PAIRS.get(pair).chainId()).writer(PAIRS.get(pair).writer())
			.seq(seq).admission(Admission.FULL).build());
	}

	private static void pauseEach(final WriterPauses pauses, final int from, final int to, final long seq) {
		IntStream.range(from, to).forEach(pair -> pause(pauses, pair, seq));
	}

	private static OptionalLong refusedFrom(final WriterPauses pauses, final int pair) {
		return pauses.refusedFrom(PAIRS.get(pair).chainId(), PAIRS.get(pair).writer());
	}

	private static boolean isPaused(final WriterPauses pauses, final int pair) {
		return pauses.isPaused(PAIRS.get(pair).chainId(), PAIRS.get(pair).writer());
	}

	private static List<Integer> held(final WriterPauses pauses) {
		return IntStream.range(0, DISTINCT).filter(pair -> isPaused(pauses, pair)).boxed().toList();
	}

	private static List<Integer> numbers(final int from, final int to) {
		return IntStream.range(from, to).boxed().toList();
	}

	@SneakyThrows
	private static void awaitIn(final CountDownLatch latch) {
		assertThat(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), is(true));
	}

	/* Every thread is waiting at the gate before the first is let through, so that they overlap */
	@SneakyThrows
	private static void atOnce(final ExecutorService threads, final IntConsumer task) {
		final CountDownLatch ready = new CountDownLatch(THREADS);
		final CountDownLatch go = new CountDownLatch(1);
		final List<Future<?>> running = IntStream.range(0, THREADS).<Future<?>>mapToObj(thread ->
			threads.submit(() -> {
				ready.countDown();
				awaitIn(go);
				task.accept(thread);
			})).toList();

		awaitIn(ready);
		go.countDown();

		for (final Future<?> finished : running) {
			finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
		}
	}

	private static OptionalLong lowestSinceTheLastResume(final List<Step> history, final int pair) {
		final List<Step> own = history.stream().filter(step -> step.pair() == pair).toList();
		final int resumed = own.stream().map(Step::isResume).toList().lastIndexOf(true);

		return own.stream().skip(resumed + 1).mapToLong(Step::seq).min();
	}

	@Property
	public void offersAgainFromTheLowestNumberRefusedSinceTheWriterLastResumedOnTheChain(
		@ForAll @Size(min = 1, max = 200) List<@From("stepsOfAFewPairs") Step> steps) {

		final WriterPauses pauses = new WriterPauses();

		for (int taken = 1; taken <= steps.size(); taken++) {
			steps.get(taken - 1).takeOn(pauses);

			for (int pair = 0; pair < A_FEW; pair++) {
				final OptionalLong lowest = lowestSinceTheLastResume(steps.subList(0, taken), pair);

				assertThat(refusedFrom(pauses, pair), equalTo(lowest));
				assertThat(isPaused(pauses, pair), is(lowest.isPresent()));
			}
		}
	}

	/* A pause takes the last place and a repeated one keeps its own, so the pair that is first in the order goes for
	   the one that is too many. It is forgotten as if its writer had resumed. */
	private static void follow(final List<Integer> inOrder, final List<Step> history, final Step step) {
		history.add(step);

		if (step.isResume()) {
			inOrder.remove(Integer.valueOf(step.pair()));
		} else if (!inOrder.contains(step.pair())) {
			inOrder.add(step.pair());
		}

		if (inOrder.size() > BOUND) {
			history.add(new Step(true, inOrder.removeFirst(), 0));
		}
	}

	@Property(tries = 200)
	public void holdsThePausesThatCameLastWhateverIsRepeatedAndResumedWhenItIsFull(
		@ForAll @IntRange(min = BOUND - 4, max = BOUND) int paused,
		@ForAll("stepsAroundTheBound") List<Step> steps) {

		final WriterPauses pauses = new WriterPauses();
		final List<Integer> inOrder = new ArrayList<>(numbers(0, paused));
		final List<Step> history = new ArrayList<>(inOrder.stream().map(pair -> new Step(false, pair, 5)).toList());

		history.forEach(step -> step.takeOn(pauses));

		for (final Step step : steps) {
			step.takeOn(pauses);
			follow(inOrder, history, step);

			assertThat(held(pauses), equalTo(inOrder.stream().sorted().toList()));
			assertThat(refusedFrom(pauses, step.pair()), equalTo(lowestSinceTheLastResume(history, step.pair())));
		}
	}

	@Example
	public void boundsTheTableAtOneThousandAndTwentyFourPauses() {
		assertThat(WriterPauses.MAX_PAUSES, is(BOUND));
	}

	@Example
	public void keepsEveryPauseUpToTheBound() {
		final WriterPauses pauses = new WriterPauses();

		pauseEach(pauses, 0, BOUND, 0);

		assertThat(held(pauses), equalTo(numbers(0, BOUND)));
	}

	@Example
	public void forgetsExactlyTheOldestPauseWhenOneMoreComes() {
		final WriterPauses pauses = new WriterPauses();

		pauseEach(pauses, 0, BOUND + 1, 0);

		assertThat(held(pauses), equalTo(numbers(1, BOUND + 1)));
	}

	@Example
	public void forgetsOnePauseForEveryPauseBeyondTheBound() {
		final WriterPauses pauses = new WriterPauses();

		pauseEach(pauses, 0, DISTINCT, 0);

		assertThat(held(pauses), equalTo(numbers(DISTINCT - BOUND, DISTINCT)));
	}

	@Example
	public void keepsAPausedPairOnItsPlaceWhenALowerSequenceNumberIsRefusedAgain() {
		final WriterPauses pauses = new WriterPauses();

		pauseEach(pauses, 0, BOUND, 5);
		pause(pauses, 0, 3);

		assertThat(refusedFrom(pauses, 0), is(OptionalLong.of(3)));

		pause(pauses, BOUND, 5);

		assertThat(held(pauses), equalTo(numbers(1, BOUND + 1)));
	}

	@Example
	public void keepsTheLowestSequenceNumberWhenWritersArePausedAtOnce() {
		final ExecutorService threads = Executors.newFixedThreadPool(THREADS);

		try {
			for (int round = 0; round < ROUNDS; round++) {
				final WriterPauses pauses = new WriterPauses();

				atOnce(threads, thread -> pause(pauses, 0, thread));

				assertThat(refusedFrom(pauses, 0), is(OptionalLong.of(0)));
			}
		} finally {
			threads.shutdownNow();
		}
	}

	@Example
	public void holdsNoMoreThanTheBoundWhenManyPairsArePausedAtOnce() {
		final ExecutorService threads = Executors.newFixedThreadPool(THREADS);
		final int share = DISTINCT / THREADS;

		try {
			for (int round = 0; round < ROUNDS / 10; round++) {
				final WriterPauses pauses = new WriterPauses();

				atOnce(threads, thread -> pauseEach(pauses, thread * share, (thread + 1) * share, 0));

				assertThat(held(pauses).size(), is(BOUND));
			}
		} finally {
			threads.shutdownNow();
		}
	}
}
