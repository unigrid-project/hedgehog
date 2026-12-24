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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.statistics.Statistics;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.unigrid.hedgehog.ledger.LedgerFixtures.*;

/* What holds of the pool after any story of transactions, blocks and rounds */
public class MempoolRulesTest {
	private static final int SENDERS = 3;
	private static final long FUNDS = 1000;
	private static final long HIGHEST_FEE = 5;

	/* What a transfer costs with its fee: a small or a large part of the funds, about all of them, or a part that adds
	   up with others to exactly the funds or to one more */
	private static final Arbitrary<Long> COSTS = Arbitraries.frequencyOf(
		Tuple.of(3, Arbitraries.longs().between(HIGHEST_FEE + 1, 100)),
		Tuple.of(3, Arbitraries.longs().between(200, 600)),
		Tuple.of(3, Arbitraries.of(200L, 400L, 401L, 600L, 601L, 800L)),
		Tuple.of(1, Arbitraries.longs().between(FUNDS - 10, FUNDS + 10)));

	/* The accounts of the senders, and last one that sends nothing */
	private static final List<AccountKey> ACCOUNTS = IntStream.rangeClosed(1, SENDERS + 1)
		.mapToObj(LedgerFixtures::account).toList();

	/* The two validators of the genesis, and three keys that they may vote in */
	private static final List<byte[]> SEEDS = seeds(1, 5);
	private static final List<LegacyWallet> WALLETS = IntStream.rangeClosed(1, 3)
		.mapToObj(secret -> new LegacyWallet(secret, true)).toList();

	/* The signature of a claim costs more than the rest of a try, and there are few of them */
	private static final Map<Redeem, Claim> CLAIMS = new HashMap<>();

	/* Every try starts from a copy, which shares the signatures that were checked before */
	private static final LedgerState FUNDED = funded();

	private static LedgerState funded() {
		final LedgerState state = stateWithSnapshot(ANY_MINT, seeds(1, 2), 100L * WALLETS.size(),
			WALLETS.stream().collect(Collectors.toMap(LegacyWallet::address, wallet -> 100L)));

		state.apply(block(state, SEEDS, IntStream.rangeClosed(1, SENDERS)
			.<Transaction>mapToObj(sender -> mint(sender, FUNDS)).toList()));
		return state;
	}

	private sealed interface Step {
	}

	/* A transaction made for the state of the moment, which its nonce, its round and its chain come from */
	private sealed interface Offer extends Step {
		Transaction on(LedgerState state);
	}

	private record Send(int sender, int recipient, long cost, long fee, int ahead) implements Offer {
		@Override
		public Transaction on(LedgerState state) {
			return transfer(state, sender, ACCOUNTS.get(recipient - 1), cost - fee, fee,
				Math.max(0, state.nonceOf(ACCOUNTS.get(sender - 1)) + ahead));
		}
	}

	private record Issue(int recipient, long amount, int number) implements Offer {
		@Override
		public Transaction on(LedgerState state) {
			return new Mint(ACCOUNTS.get(recipient - 1), amount, reference(SENDERS + number));
		}
	}

	private record Redeem(int wallet, int recipient) implements Offer {
		@Override
		public Transaction on(LedgerState state) {
			return CLAIMS.computeIfAbsent(this,
				redeem -> WALLETS.get(wallet).claim(ACCOUNTS.get(recipient - 1), state.chainId()));
		}
	}

	private record Cast(int voter, int candidate, Vote.Action action) implements Offer {
		@Override
		public Transaction on(LedgerState state) {
			return Vote.signed(seed(voter), key(candidate), action, state.round(), state.chainId());
		}
	}

	/* A block of what only other nodes were offered, and then of so many of what the pool proposes */
	private record Commit(List<Offer> elsewhere, int proposed, boolean inTheNextRound) implements Step {
	}

	private record DropVotes(int roundsAhead) implements Step {
	}

	private enum Outcome {
		FOUND_ROOM, REPLACED_ONE, DROPPED_ONE, FOUND_NO_ROOM, REFUSED
	}

	/* The pool under test, and beside it a plain list of what must wait in it: in the order it came, where one that
	   replaced another has the place of the first */
	private static final class Story {
		private final LedgerState state = FUNDED.copy();
		private final List<Transaction> waiting = new ArrayList<>();
		private final Mempool mempool;
		private final int places;

		/* The senders of whom a block took a transfer that did not wait here, while others of theirs do. What waits was
		   covered together with what waited beside it and not with what was spent instead, so the balance may cover
		   each of these transfers and no longer all of them. */
		private final Set<AccountKey> spentElsewhere = new HashSet<>();

		private Story(int places) {
			this.places = places;
			this.mempool = new Mempool(places);
		}

		private void play(Step step) {
			switch (step) {
				case Offer offer -> admit(offer.on(state));
				case Commit commit -> commit(commit);
				case DropVotes drop -> dropVotesBefore(state.round() + drop.roundsAhead());
			}

			spentElsewhere.removeIf(sender -> transfersOf(sender, waiting).isEmpty());
		}

		/* A pool with room takes all that is good. A full one may refuse that, or drop one transfer for it. */
		private void admit(Transaction transaction) {
			final int place = IntStream.range(0, waiting.size())
				.filter(i -> slotOf(waiting.get(i)).equals(slotOf(transaction))).findFirst().orElse(waiting.size());
			final boolean good = transaction instanceof Transfer transfer ? isGood(transfer)
				: place == waiting.size() && state.rejectionOf(transaction).isEmpty();
			final boolean taken = mempool.admit(transaction, state).isEmpty();

			assertThat(taken, is(good && (taken || place < places)));

			if (!taken) {
				Statistics.collect(good ? Outcome.FOUND_NO_ROOM : Outcome.REFUSED);
			} else if (place < waiting.size()) {
				waiting.set(place, transaction);
				Statistics.collect(Outcome.REPLACED_ONE);
			} else {
				waiting.add(transaction);
				Statistics.collect(waiting.size() > places ? Outcome.DROPPED_ONE : Outcome.FOUND_ROOM);
			}

			if (waiting.size() > places) {
				final List<Transaction> dropped = waiting.stream().filter(held -> !mempool.holds(held)).toList();

				assertThat(dropped, hasSize(1));
				assertThat(dropped.getFirst(), instanceOf(Transfer.class));
				assertThat(dropped.getFirst().equals(transaction), is(false));
				waiting.removeAll(dropped);
			}
		}

		/* In the window, for a higher fee than the one it replaces, and covered with all else the sender has waiting */
		private boolean isGood(Transfer transfer) {
			final long ahead = transfer.nonce() - state.nonceOf(transfer.sender());
			final List<Transfer> held = transfersOf(transfer.sender(), waiting);
			final long others = cost(held.stream().filter(other -> other.nonce() != transfer.nonce()));

			return ahead >= 0 && ahead < Mempool.NONCE_WINDOW
				&& held.stream().noneMatch(other -> other.nonce() == transfer.nonce() && other.fee() >= transfer.fee())
				&& others + cost(Stream.of(transfer)) <= state.balanceOf(transfer.sender());
		}

		private void commit(Commit commit) {
			final long time = state.tipTime() + (commit.inTheNextRound() ? HOUR : 0);
			final List<Transaction> taken = state.applicable(time,
				Stream.concat(commit.elsewhere().stream().map(offer -> offer.on(state)),
					mempool.proposable(commit.proposed(), state).stream()).toList());

			if (taken.isEmpty() && !state.emptyBlockDueAt(time)) {
				return;
			}

			final Block block = block(state, SEEDS, state.validators().size(), time, taken);

			taken.stream().filter(transaction -> !waiting.contains(transaction)).filter(Transfer.class::isInstance)
				.forEach(transfer -> spentElsewhere.add(((Transfer) transfer).sender()));
			state.apply(block);
			mempool.removeCommitted(block, state);

			/* Of a sender who spent elsewhere the pool may drop more than what the balance does not cover alone */
			waiting.removeIf(held -> !isStillGood(held) || held instanceof Transfer transfer
				&& spentElsewhere.contains(transfer.sender()) && !mempool.holds(held));
		}

		private boolean isStillGood(Transaction held) {
			return held instanceof Transfer transfer ? transfer.nonce() >= state.nonceOf(transfer.sender())
				&& cost(Stream.of(transfer)) <= state.balanceOf(transfer.sender()) : state.rejectionOf(held).isEmpty();
		}

		private void dropVotesBefore(long round) {
			mempool.dropVotesBefore(round);
			waiting.removeIf(held -> held instanceof Vote vote && vote.round() < round);
		}

		private void assertSound() {
			final List<Transaction> all = mempool.peek(Integer.MAX_VALUE);

			assertThat(mempool.size(), equalTo(waiting.size()));
			assertThat(waiting.size(), lessThanOrEqualTo(places));
			assertThat(mempool.holdsVotes(), is(waiting.stream().anyMatch(Vote.class::isInstance)));

			/* The place of a transfer is its sender's, who gives it to the next of its nonces */
			assertThat(all.stream().map(MempoolRulesTest::whoseTurn).toList(),
				equalTo(waiting.stream().map(MempoolRulesTest::whoseTurn).toList()));

			for (int count = 0; count <= all.size(); count++) {
				assertThat(mempool.peek(count), equalTo(all.subList(0, count)));
			}

			final List<Transaction> proposable = mempool.proposable(Integer.MAX_VALUE, state);
			final List<Transaction> applicable = state.applicable(state.tipTime(), proposable);

			for (int count = 0; count <= proposable.size(); count++) {
				assertThat(mempool.proposable(count, state), equalTo(proposable.subList(0, count)));
			}

			assertThat(proposable.stream().filter(held -> !(held instanceof Transfer)).toList(),
				equalTo(waiting.stream().filter(held -> !(held instanceof Transfer)).toList()));

			ACCOUNTS.forEach(sender -> assertSound(sender, all, proposable, applicable));
		}

		private void assertSound(AccountKey sender, List<Transaction> all, List<Transaction> proposable,
			List<Transaction> applicable) {
			final List<Transfer> held = transfersOf(sender, waiting).stream()
				.sorted(Comparator.comparingLong(Transfer::nonce)).toList();
			final long next = state.nonceOf(sender);
			final List<Transfer> run = IntStream.range(0, held.size()).filter(i -> held.get(i).nonce() == next + i)
				.mapToObj(held::get).toList();

			assertThat(transfersOf(sender, all), equalTo(held));
			assertThat(transfersOf(sender, proposable), equalTo(run));

			if (!spentElsewhere.contains(sender)) {
				assertThat(transfersOf(sender, applicable), equalTo(run));
				assertThat(cost(held.stream()), lessThanOrEqualTo(state.balanceOf(sender)));
			}
		}
	}

	/* What only one transaction can be about */
	private static List<Object> slotOf(Transaction transaction) {
		return switch (transaction) {
			case Mint mint -> List.of(mint.reference());
			case Vote vote -> List.of(vote.voter(), vote.candidate());
			case Claim claim -> List.of(claim.address());
			case Transfer transfer -> List.of(transfer.sender(), transfer.nonce());
		};
	}

	private static Object whoseTurn(Transaction transaction) {
		return transaction instanceof Transfer transfer ? transfer.sender() : transaction;
	}

	private static List<Transfer> transfersOf(AccountKey sender, List<Transaction> transactions) {
		return transactions.stream().filter(Transfer.class::isInstance).map(Transfer.class::cast)
			.filter(transfer -> transfer.sender().equals(sender)).toList();
	}

	private static long cost(Stream<Transfer> transfers) {
		return transfers.mapToLong(transfer -> transfer.amount() + transfer.fee()).sum();
	}

	private static Arbitrary<Offer> sends(Arbitrary<Integer> ahead) {
		return Combinators.combine(Arbitraries.frequency(Tuple.of(3, 1), Tuple.of(1, 2), Tuple.of(1, SENDERS)),
			Arbitraries.frequency(Tuple.of(1, 1), Tuple.of(1, 2), Tuple.of(4, SENDERS + 1)), COSTS,
			Arbitraries.longs().between(0, HIGHEST_FEE), ahead).as(Send::new);
	}

	private static Arbitrary<Offer> offers(Arbitrary<Integer> ahead) {
		final Arbitrary<Integer> recipients = Arbitraries.integers().between(1, SENDERS + 1);

		return Arbitraries.frequencyOf(Tuple.of(12, sends(ahead)),
			Tuple.of(2, Combinators.combine(recipients, Arbitraries.longs().between(1, 100),
				Arbitraries.integers().between(1, 4)).as(Issue::new)),
			Tuple.of(1, Combinators.combine(Arbitraries.integers().between(0, WALLETS.size() - 1), recipients)
				.as(Redeem::new)),
			Tuple.of(4, Combinators.combine(Arbitraries.frequency(Tuple.of(4, 1), Tuple.of(4, 2), Tuple.of(1, 3)),
				Arbitraries.frequency(Tuple.of(1, 2), Tuple.of(4, 3), Tuple.of(4, 4), Tuple.of(4, 5)),
				Arbitraries.frequency(Tuple.of(4, Vote.Action.ADD), Tuple.of(1, Vote.Action.REMOVE))).as(Cast::new)));
	}

	@Provide
	Arbitrary<List<Step>> stories() {
		final Arbitrary<Integer> ahead = Arbitraries.frequency(Tuple.of(8, 0), Tuple.of(6, 1), Tuple.of(4, 2),
			Tuple.of(2, 3), Tuple.of(1, Mempool.NONCE_WINDOW - 1), Tuple.of(1, Mempool.NONCE_WINDOW), Tuple.of(1, -1));
		final Arbitrary<Commit> commits = Combinators.combine(offers(Arbitraries.just(0)).list().ofMaxSize(3),
			Arbitraries.integers().between(0, 5), Arbitraries.frequency(Tuple.of(3, false), Tuple.of(1, true)))
			.as(Commit::new);

		return Arbitraries.<Step>frequencyOf(Tuple.of(16, offers(ahead)), Tuple.of(3, commits),
			Tuple.of(1, Arbitraries.integers().between(0, 1).map(DropVotes::new)))
			.list().ofMaxSize(40).withSizeDistribution(RandomDistribution.uniform());
	}

	@Property(tries = 200, edgeCases = EdgeCasesMode.NONE)
	public void shouldKeepWhatIsGoodInTheOrderItCameAndHandOutWhatABlockCanTake(
		@ForAll @IntRange(min = 1, max = 10) int places, @ForAll("stories") List<Step> steps) {
		final Story story = new Story(places);

		for (final Step step : steps) {
			story.play(step);
			story.assertSound();
		}

		Statistics.coverage(coverage -> Arrays.stream(Outcome.values())
			.forEach(outcome -> coverage.check(outcome).percentage(share -> share > 1)));
	}
}
