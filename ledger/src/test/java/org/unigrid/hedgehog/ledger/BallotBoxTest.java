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

package org.unigrid.hedgehog.ledger;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.EdgeCasesMode;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.RandomDistribution;
import net.jqwik.api.Tuple;
import net.jqwik.api.statistics.Statistics;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.unigrid.hedgehog.ledger.LedgerFixtures.*;

public class BallotBoxTest {
	private static final byte[] CHAIN = new byte[Digests.HASH_SIZE];
	private static final byte[] A = Digests.sha512("a".getBytes(StandardCharsets.US_ASCII));
	private static final byte[] B = Digests.sha512("b".getBytes(StandardCharsets.US_ASCII));
	private static final Ballot.Type PREVOTE = Ballot.Type.PREVOTE;
	private static final Ballot.Type PRECOMMIT = Ballot.Type.PRECOMMIT;
	private static final int LAST_VIEW = 3;
	private static final int MOST_VALIDATORS = 7;

	/* The keys of the most validators there are, and last the one that is a stranger to any of the sets */
	private static final List<AccountKey> KEYS = IntStream.rangeClosed(1, MOST_VALIDATORS + 1)
		.mapToObj(LedgerFixtures::key).toList();

	/* What a ballot can be for, and last a block that no ballot names */
	private static final List<byte[]> HASHES = List.of(A, B, Ballot.NIL,
		Digests.sha512("c".getBytes(StandardCharsets.US_ASCII)));

	/* A signature costs more than the rest of a try, so every ballot is signed once for all of them */
	private static final Map<Said, Ballot> SIGNED = new HashMap<>();

	private static BallotBox box() {
		return new BallotBox(1, new ValidatorSet(seeds(1, 4).stream().map(Ed25519::publicKey).toList()), CHAIN);
	}

	private static Ballot forged(Ballot.Type type, int validator, int view, byte[] hash) {
		return new Ballot(type, 1, view, hash, key(validator), ballot(type, validator + 1, view, hash).signature());
	}

	private static Ballot ballot(Ballot.Type type, int validator, int view, byte[] hash) {
		return Ballot.signed(type, seed(validator), CHAIN, 1, view, hash);
	}

	private enum Fault {
		NONE, SIGNATURE, HEIGHT
	}

	private sealed interface Step {
	}

	private record Said(Ballot.Type type, int validator, int view, int hash, Fault fault) implements Step {
		private Ballot ballot() {
			return SIGNED.computeIfAbsent(this, said -> switch (fault) {
				case NONE -> BallotBoxTest.ballot(type, validator, view, HASHES.get(hash));
				case SIGNATURE -> forged(type, validator, view, HASHES.get(hash));
				case HEIGHT -> Ballot.signed(type, seed(validator), CHAIN, 2, view, HASHES.get(hash));
			});
		}
	}

	private record Seen(int validator, int view) implements Step {
		private AccountKey key() {
			return KEYS.get(validator - 1);
		}
	}

	private record Script(int validators, List<Step> steps) {
	}

	/* What the box must answer, worked out anew for every question from plain lists of what it was told: the first
	   ballot of each validator for each type and view, and the first one that contradicts it */
	private static final class Told {
		private final List<AccountKey> validators;
		private final List<Ballot> first = new ArrayList<>();
		private final List<BallotBox.Equivocation> contradictions = new ArrayList<>();
		private final Map<AccountKey, Integer> reached = new HashMap<>();

		private Told(List<AccountKey> validators) {
			this.validators = validators;
		}

		private BallotBox.Result hears(Ballot ballot, Fault fault) {
			final Ballot earlier = ballots(ballot.type(), ballot.view()).stream()
				.filter(held -> held.validator().equals(ballot.validator())).findFirst().orElse(null);

			if (fault == Fault.HEIGHT || !validators.contains(ballot.validator())) {
				return BallotBox.Result.REFUSED;
			}

			if (earlier != null && (isFor(ballot.blockHash(), earlier)
				|| contradictions.stream().anyMatch(known -> known.first().equals(earlier)))) {
				return BallotBox.Result.DUPLICATE;
			}

			if (fault == Fault.SIGNATURE) {
				return BallotBox.Result.REFUSED;
			}

			if (earlier != null) {
				contradictions.add(new BallotBox.Equivocation(earlier, ballot));
				return BallotBox.Result.EQUIVOCATION;
			}

			first.add(ballot);
			sees(ballot.validator(), ballot.view());
			return BallotBox.Result.ADDED;
		}

		private boolean sees(AccountKey validator, int view) {
			final boolean raised = validators.contains(validator) && view > reached.getOrDefault(validator, -1);

			if (raised) {
				reached.put(validator, view);
			}

			return raised;
		}

		private List<Ballot> ballots(Ballot.Type type, int view) {
			return first.stream().filter(ballot -> ballot.type() == type && ballot.view() == view).toList();
		}

		private boolean isQuorum(int count) {
			return 3 * count > 2 * validators.size();
		}

		private boolean isReachedByOneThird(int view) {
			return 3 * reached.values().stream().filter(highest -> highest >= view).count() > validators.size();
		}

		private OptionalInt skipTo(int current) {
			return IntStream.rangeClosed(Math.max(0, current + 1), LAST_VIEW + 2).filter(this::isReachedByOneThird)
				.max();
		}
	}

	private static boolean isFor(byte[] hash, Ballot ballot) {
		return Arrays.equals(hash, ballot.blockHash());
	}

	/* Most ballots are for one block in the first views, or there would hardly ever be a quorum. The validator past the
	   last one is a stranger. */
	private static Arbitrary<Step> steps(int validators) {
		final Arbitrary<Integer> anyone = Arbitraries.integers().between(1, validators + 1);
		final Arbitrary<Step> said = Combinators.combine(Arbitraries.of(Ballot.Type.class), anyone,
			Arbitraries.frequency(Tuple.of(6, 0), Tuple.of(3, 1), Tuple.of(1, 2), Tuple.of(1, LAST_VIEW)),
			Arbitraries.frequency(Tuple.of(6, 0), Tuple.of(1, 1), Tuple.of(3, 2)),
			Arbitraries.frequency(Tuple.of(12, Fault.NONE), Tuple.of(1, Fault.SIGNATURE), Tuple.of(1, Fault.HEIGHT)))
			.as(Said::new);
		final Arbitrary<Step> seen = Combinators.combine(anyone, Arbitraries.integers().between(-1, LAST_VIEW + 2))
			.as(Seen::new);

		return Arbitraries.frequencyOf(Tuple.of(8, said), Tuple.of(1, seen));
	}

	@Provide
	Arbitrary<Script> scripts() {
		return Arbitraries.integers().between(1, MOST_VALIDATORS)
			.flatMap(validators -> steps(validators).list().ofMaxSize(60)
				.withSizeDistribution(RandomDistribution.uniform()).map(steps -> new Script(validators, steps)));
	}

	@Property(tries = 300, edgeCases = EdgeCasesMode.NONE)
	public void shouldAnswerByTheFirstBallotOfEachValidatorWhateverItIsTold(@ForAll("scripts") Script script) {
		final List<AccountKey> validators = KEYS.subList(0, script.validators());
		final BallotBox box = new BallotBox(1, new ValidatorSet(validators), CHAIN);
		final Told told = new Told(validators);

		for (final Step step : script.steps()) {
			switch (step) {
				case Said said ->
					assertThat(box.add(said.ballot()), equalTo(told.hears(said.ballot(), said.fault())));
				case Seen seen ->
					assertThat(box.seen(seen.key(), seen.view()), is(told.sees(seen.key(), seen.view())));
			}
		}

		for (final Ballot.Type type : Ballot.Type.values()) {
			IntStream.rangeClosed(0, LAST_VIEW + 1).forEach(view -> assertAnswersForASlot(box, told, type, view));
		}

		for (int view = -1; view <= LAST_VIEW + 3; view++) {
			assertThat(box.skipTo(view), equalTo(told.skipTo(view)));
			assertThat(box.oneThirdFrom(view), is(told.isReachedByOneThird(view)));
		}

		for (final AccountKey key : KEYS) {
			assertThat(box.ballotsBy(key),
				equalTo(told.first.stream().filter(ballot -> ballot.validator().equals(key)).toList()));
		}

		assertThat(box.evidence(), equalTo(told.contradictions));
		assertThat(box.size(), equalTo(told.first.size()));

		requireShare("a contradiction", !told.contradictions.isEmpty(), 40);
		requireShare("a quorum for one block", box.quorumFor(PRECOMMIT, 0, A), 5);
		requireShare("a quorum of ballots that differ", box.quorumAny(PREVOTE, 0)
			&& HASHES.stream().noneMatch(hash -> box.quorumFor(PREVOTE, 0, hash)), 5);
		requireShare("a view to skip to", box.skipTo(0).isPresent(), 50);
	}

	/* The answers say little if what they are about hardly ever comes up, so it must in this many percent of the tries */
	private static void requireShare(String what, boolean cameUp, int least) {
		Statistics.label(what).collect(cameUp)
			.coverage(coverage -> coverage.check(true).percentage(share -> share > least));
	}

	private static void assertAnswersForASlot(BallotBox box, Told told, Ballot.Type type, int view) {
		final List<Ballot> slot = told.ballots(type, view);

		assertThat(box.countAny(type, view), equalTo(slot.size()));
		assertThat(box.quorumAny(type, view), is(told.isQuorum(slot.size())));

		for (final byte[] hash : HASHES) {
			final List<Ballot> matching = slot.stream().filter(ballot -> isFor(hash, ballot)).toList();

			assertThat(box.ballotsFor(type, view, hash), equalTo(matching));
			assertThat(box.count(type, view, hash), equalTo(matching.size()));
			assertThat(box.quorumFor(type, view, hash), is(told.isQuorum(matching.size())));
			matching.forEach(ballot -> assertThat(box.holds(ballot), is(true)));

			for (final AccountKey key : KEYS) {
				final Ballot unsigned = new Ballot(type, 1, view, hash, key, new byte[Ed25519.SIGNATURE_SIZE]);

				assertThat(box.has(unsigned), is(matching.stream().anyMatch(held -> held.validator().equals(key))));
				assertThat(box.holds(unsigned), is(false));
			}

			if (type == PRECOMMIT) {
				assertThat(box.endorsements(view, hash), equalTo(matching.stream().map(Ballot::endorsement)
					.sorted(Comparator.comparing(endorsement -> endorsement.signer().toString())).toList()));
			}
		}
	}

	@Example
	public void shouldKeepTheFirstBallotAndRecordAnEquivocation() {
		final BallotBox box = box();

		assertThat(box.add(ballot(PREVOTE, 1, 0, A)), equalTo(BallotBox.Result.ADDED));
		assertThat(box.add(ballot(PREVOTE, 1, 0, A)), equalTo(BallotBox.Result.DUPLICATE));
		assertThat(box.add(ballot(PREVOTE, 1, 0, B)), equalTo(BallotBox.Result.EQUIVOCATION));

		assertThat(box.count(PREVOTE, 0, A), equalTo(1));
		assertThat(box.count(PREVOTE, 0, B), equalTo(0));
		assertThat(box.evidence().size(), equalTo(1));
		assertThat(box.evidence().get(0).first(), equalTo(ballot(PREVOTE, 1, 0, A)));
		assertThat(box.evidence().get(0).second(), equalTo(ballot(PREVOTE, 1, 0, B)));
		assertThat(box.has(ballot(PREVOTE, 1, 0, A)), is(true));
		assertThat(box.has(ballot(PREVOTE, 1, 0, B)), is(false));
	}

	@Example
	public void shouldKeepOnePieceOfEvidenceForAValidatorThatKeepsSayingOtherThings() {
		final BallotBox box = box();
		final byte[] other = Digests.sha512("c".getBytes(StandardCharsets.US_ASCII));

		box.add(ballot(PREVOTE, 1, 0, A));

		assertThat(box.add(ballot(PREVOTE, 1, 0, B)), equalTo(BallotBox.Result.EQUIVOCATION));
		assertThat(box.add(ballot(PREVOTE, 1, 0, B)), equalTo(BallotBox.Result.DUPLICATE));
		assertThat(box.add(ballot(PREVOTE, 1, 0, other)), equalTo(BallotBox.Result.DUPLICATE));

		assertThat(box.evidence().size(), equalTo(1));
		assertThat(box.evidence().get(0).second(), equalTo(ballot(PREVOTE, 1, 0, B)));
		assertThat(box.add(ballot(PREVOTE, 1, 1, B)), equalTo(BallotBox.Result.ADDED));
		assertThat(box.add(ballot(PREVOTE, 1, 1, A)), equalTo(BallotBox.Result.EQUIVOCATION));
		assertThat(box.evidence().size(), equalTo(2));
	}

	@Example
	public void shouldRefuseAnotherHeightAndAKeyOutsideTheSet() {
		final BallotBox box = box();

		assertThat(box.add(Ballot.signed(PREVOTE, seed(1), CHAIN, 2, 0, A)), equalTo(BallotBox.Result.REFUSED));
		assertThat(box.add(ballot(PREVOTE, 9, 0, A)), equalTo(BallotBox.Result.REFUSED));
		assertThat(box.countAny(PREVOTE, 0), equalTo(0));
		assertThat(box.size(), equalTo(0));
	}

	@Example
	public void shouldRefuseABallotThatIsNotSignedByItsValidatorAndCountItNowhere() {
		final BallotBox box = box();

		assertThat(box.add(forged(PREVOTE, 1, 7, A)), equalTo(BallotBox.Result.REFUSED));
		assertThat(box.add(forged(PREVOTE, 2, 7, A)), equalTo(BallotBox.Result.REFUSED));

		assertThat(box.countAny(PREVOTE, 7), equalTo(0));
		assertThat(box.size(), equalTo(0));
		assertThat(box.ballotsBy(key(1)).size(), equalTo(0));
		assertThat(box.skipTo(0).isPresent(), is(false));
	}

	@Example
	public void shouldRefuseABallotSignedForAnotherChain() {
		final BallotBox box = box();
		final byte[] otherChain = new byte[Digests.HASH_SIZE];

		otherChain[0] = 1;

		assertThat(box.add(Ballot.signed(PRECOMMIT, seed(1), otherChain, 1, 0, A)),
			equalTo(BallotBox.Result.REFUSED));
		assertThat(box.size(), equalTo(0));
	}

	@Example
	public void shouldNotLetAForgedSecondBallotBecomeEvidence() {
		final BallotBox box = box();

		box.add(ballot(PREVOTE, 1, 0, A));

		assertThat(box.add(forged(PREVOTE, 1, 0, B)), equalTo(BallotBox.Result.REFUSED));
		assertThat(box.evidence().size(), equalTo(0));
		assertThat(box.add(ballot(PREVOTE, 1, 0, B)), equalTo(BallotBox.Result.EQUIVOCATION));
		assertThat(box.evidence().size(), equalTo(1));
	}

	@Example
	public void shouldNotVerifyABallotItAlreadyHolds() {
		final BallotBox box = box();
		final Ballot held = ballot(PREVOTE, 1, 0, A);
		final Ballot replayed = ConsensusFixtures.forged(held);

		box.add(held);

		assertThat(box.add(replayed), equalTo(BallotBox.Result.DUPLICATE));
	}

	@Example
	public void shouldHandOutTheEndorsementsOfAHashInKeyOrder() {
		final BallotBox box = box();
		final List<Integer> reverseKeyOrder = IntStream.rangeClosed(1, 4).boxed()
			.sorted(Comparator.comparing((Integer validator) -> key(validator)).reversed()).toList();

		reverseKeyOrder.forEach(validator -> box.add(ballot(PRECOMMIT, validator, 2, validator == 2 ? B : A)));

		final List<AccountKey> signers = box.endorsements(2, A).stream().map(Endorsement::signer).toList();

		assertThat(signers, equalTo(Stream.of(1, 3, 4).map(validator -> key(validator)).sorted().toList()));
	}

	@Example
	public void shouldIgnoreANegativeView() {
		final BallotBox box = box();

		box.seen(key(1), -3);
		box.seen(key(2), -3);

		assertThat(box.skipTo(-5).isPresent(), is(false));
	}

	@Example
	public void shouldSayWhetherAViewSeenRaisedTheHighestViewOfThatValidator() {
		final BallotBox box = box();

		assertThat(box.seen(key(1), 5), is(true));
		assertThat(box.seen(key(1), 5), is(false));
		assertThat(box.seen(key(1), 3), is(false));
		assertThat(box.seen(key(1), 6), is(true));
		assertThat(box.seen(key(2), 5), is(true));
		assertThat(box.seen(key(9), 7), is(false));
		assertThat(box.seen(key(3), -1), is(false));
		assertThat(box.skipTo(0).getAsInt(), equalTo(5));
	}

	@Example
	public void shouldKeepToThePrevotesOfTheFirstQuorumInTheOrderOfTheirSigners() {
		final BallotBox box = box();
		final List<Ballot> firstThree = List.of(ballot(PREVOTE, 3, 0, A), ballot(PREVOTE, 1, 0, A),
			ballot(PREVOTE, 4, 0, A));
		final List<Ballot> bySigner = firstThree.stream().sorted(Comparator.comparing(Ballot::validator)).toList();

		firstThree.forEach(prevote -> {
			assertThat(box.polkaFor(0, A), equalTo(List.of()));
			box.add(prevote);
		});

		assertThat(box.polkaFor(0, A), equalTo(bySigner));
		box.add(ballot(PREVOTE, 2, 0, A));
		assertThat(box.polkaFor(0, A), equalTo(bySigner));
		assertThat(box.polkaFor(0, B), equalTo(List.of()));
		assertThat(box.polkaFor(1, A), equalTo(List.of()));
	}
}
