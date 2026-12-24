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

package org.unigrid.hedgehog.proxy.chain;

import java.util.List;
import java.util.stream.Stream;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.EdgeCasesMode;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.RandomDistribution;
import net.jqwik.api.Tuple;
import net.jqwik.api.statistics.Statistics;

public class ChainStateTest {
	private sealed interface Step permits Offered, Checked, Passed, Trimmed, GapsExpired, Anchored, EndedForgotten {
	}

	private record Offered(ChainModel.Draft draft) implements Step {
	}

	private record Checked(ChainModel.Draft draft, int pendingBytes) implements Step {
	}

	private record Passed(int millis) implements Step {
	}

	private record Trimmed() implements Step {
	}

	private record GapsExpired() implements Step {
	}

	private record Anchored(int writer, int place, boolean last) implements Step {
	}

	private record EndedForgotten(int leadMillis) implements Step {
	}

	private static Arbitrary<Integer> writers() {
		return Arbitraries.integers().between(0, ChainModel.WRITERS - 1);
	}

	private static Arbitrary<Boolean> rarely() {
		return Arbitraries.frequency(Tuple.of(6, false), Tuple.of(1, true));
	}

	/* Mostly the next entry of a feed or one a little past it, now and then one it already took. The clock of a few
	   writers is off by as much as a chain takes, or by a second more. */
	private static Arbitrary<ChainModel.Draft> drafts() {
		final int window = ChainModel.WINDOW_SECONDS;
		final Arbitrary<Integer> places = Arbitraries.frequency(Tuple.of(10, 0), Tuple.of(5, 1), Tuple.of(3, 2),
			Tuple.of(1, 3), Tuple.of(1, -1), Tuple.of(1, -2));
		final Arbitrary<ChainModel.Flaw> flaws = Arbitraries.frequencyOf(Tuple.of(3,
			Arbitraries.just(ChainModel.Flaw.NONE)), Tuple.of(1, Arbitraries.of(ChainModel.Flaw.class)));
		final Arbitrary<Integer> leads = Arbitraries.frequencyOf(Tuple.of(12, Arbitraries.integers().between(-2, 2)),
			Tuple.of(1, Arbitraries.of(-window - 1, -window, window, window + 1)));

		return Combinators.combine(writers(), places, flaws, Arbitraries.of(false, false, false, true), leads, rarely())
			.as(ChainModel.Draft::new);
	}

	/* Half seconds, so that the clock often stands exactly where an entry gets too old */
	private static Arbitrary<Integer> halfSeconds(int from, int to) {
		return Arbitraries.integers().between(from, to).map(halves -> halves * 500);
	}

	@Provide
	Arbitrary<List<Step>> steps() {
		return Arbitraries.<Step>frequencyOf(Tuple.of(16, drafts().map(Offered::new)),
			Tuple.of(4, Combinators.combine(drafts(), Arbitraries.integers().between(0, ChainModel.MAX_ENTRY_BYTES))
				.as(Checked::new)),
			Tuple.of(5, halfSeconds(0, 8).map(Passed::new)), Tuple.of(1, Arbitraries.just(new Trimmed())),
			Tuple.of(4, Arbitraries.just(new GapsExpired())), Tuple.of(4, halfSeconds(-4, 4).map(EndedForgotten::new)),
			Tuple.of(1, Combinators.combine(writers(), Arbitraries.integers().between(0, 3), rarely()).as(Anchored::new)))
			.list().ofMaxSize(100).withSizeDistribution(RandomDistribution.uniform());
	}

	/* Room for one to six of the larger entries, which a few writers fill again and again, exactly or almost */
	@Provide
	Arbitrary<Long> capacities() {
		final Arbitrary<Long> any = Arbitraries.longs().between(ChainModel.MAX_ENTRY_BYTES, 6L * ChainModel.MAX_ENTRY_BYTES);

		return Arbitraries.oneOf(any, any.map(bytes -> bytes - bytes % ChainFixtures.ENTRY_SIZE));
	}

	/* The rules one by one are in the other tests of the chain. Here writers of all kinds meet in a small chain, in any
	   order and while time passes, and every rule has to hold after every step. */
	@Property(tries = 200, edgeCases = EdgeCasesMode.NONE)
	public void shouldKeepToItsRulesThroughAnyOperations(@ForAll("steps") List<Step> steps,
		@ForAll("capacities") long capacityBytes) {

		final ChainModel chain = new ChainModel(capacityBytes);

		for (final Step step : steps) {
			switch (step) {
				case Offered offered -> chain.offer(offered.draft());
				case Checked checked -> chain.check(checked.draft(), checked.pendingBytes());
				case Passed passed -> chain.pass(passed.millis());
				case Trimmed trimmed -> chain.trim();
				case GapsExpired expired -> chain.expireGaps();
				case Anchored anchored -> chain.anchor(anchored.writer(), anchored.place(), anchored.last());
				case EndedForgotten forgotten -> chain.forgetEnded(forgotten.leadMillis());
			}
		}

		Statistics.coverage(coverage -> Stream.concat(Stream.of(Admission.values()),
			Stream.of(ChainModel.Event.values())).forEach(seen -> coverage.check(seen).count(count -> count > 0)));
	}
}
