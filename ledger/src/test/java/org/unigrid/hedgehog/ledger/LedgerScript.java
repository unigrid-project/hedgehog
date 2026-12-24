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
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.Tuple;
import net.jqwik.api.statistics.Statistics;
import net.jqwik.api.statistics.StatisticsCollector;
import static org.unigrid.hedgehog.ledger.LedgerFixtures.*;

/* What happens on a chain, block by block, said in small numbers, so a chain that fails shrinks to a short one. Who
   pays, how much is left to send and which nonce is next is read from the model when the block is made, so that most
   of it can be carried out. The state under test has no part in making a block, not even in its root. */
record LedgerScript(int foundation, List<Long> owed, long unlisted, List<Step> steps) {
	static final long ROUND = 60_000;
	private static final long MOST_OWED = 300;

	/* Keys are made once, as making one costs as much as a signature */
	private static final List<byte[]> SEEDS = Stream.of(seeds(1, 4), seeds(201, 3),
		IntStream.rangeClosed(1, 4).mapToObj(LedgerFixtures::accountSeed).toList()).flatMap(List::stream).toList();
	private static final List<AccountKey> KEYS = SEEDS.stream().map(Ed25519::publicKey).toList();
	private static final Map<AccountKey, byte[]> SEED_OF = new HashMap<>();
	private static final List<AccountKey> FOUNDATION = KEYS.subList(0, 4);
	private static final List<AccountKey> GRIDNODES = KEYS.subList(4, 7);
	private static final List<AccountKey> ACCOUNTS = KEYS.subList(7, 11);
	private static final List<LegacyWallet> WALLETS = List.of(new LegacyWallet(1, true), new LegacyWallet(2, true),
		new LegacyWallet(3, false));
	private static final List<LegacyAddress> LEGACY = WALLETS.stream().map(LegacyWallet::address).toList();

	static final List<Address> EVERYONE = Stream.<Address>concat(KEYS.stream(), LEGACY.stream()).toList();

	static {
		IntStream.range(0, KEYS.size()).forEach(i -> SEED_OF.put(KEYS.get(i), SEEDS.get(i)));
	}

	LedgerModel model() {
		return new LedgerModel(genesis(), snapshot());
	}

	LedgerState state(LedgerAuthority authority) {
		final Map<LegacyAddress, Long> balances = snapshot();

		return new LedgerState(genesis(), authority, address -> balances.getOrDefault(address, 0L));
	}

	/* The total of a snapshot that is not the sum of the three balances either has addresses this test does not know,
	   or falls short of what it owes */
	private LedgerGenesis genesis() {
		final long listed = owed.stream().mapToLong(Long::longValue).sum();

		return new LedgerGenesis(GENESIS_TIME, ROUND, new ValidatorSet(FOUNDATION.subList(0, foundation)),
			SNAPSHOT_HASH, Math.max(0, listed + unlisted));
	}

	private Map<LegacyAddress, Long> snapshot() {
		final Map<LegacyAddress, Long> balances = new HashMap<>();

		IntStream.range(0, owed.size()).forEach(i -> balances.put(LEGACY.get(i), owed.get(i)));
		return balances;
	}

	private static <T> T pick(List<T> all, int n) {
		return all.get(n % all.size());
	}

	/* A key that has something to send besides the fee, as long as there is one */
	private static AccountKey payer(LedgerModel model, int n, long fee) {
		final List<AccountKey> able = KEYS.stream().filter(key -> model.balanceOf(key) > fee).toList();

		return pick(able.isEmpty() ? KEYS : able, n);
	}

	private static Transfer transfer(LedgerModel model, AccountKey sender, int to, long amount, long fee, long nonce) {
		return Transfer.signed(SEED_OF.get(sender), pick(EVERYONE, to), amount, fee, nonce, model.chainId());
	}

	sealed interface Move permits Minting, Paying, Emptying, Claiming, Voting {
		List<Transaction> on(LedgerModel model);
	}

	record Minting(int to, long amount, boolean again) implements Move {
		@Override
		public List<Transaction> on(LedgerModel model) {
			final Reference fresh = reference(model.references().size());

			return List.of(new Mint(pick(EVERYONE, to), amount,
				again ? model.references().stream().findFirst().orElse(fresh) : fresh));
		}
	}

	/* A part of what the sender holds, which the fee can lift above the whole of it */
	record Paying(int from, int to, int percent, long fee, int ahead) implements Move {
		@Override
		public List<Transaction> on(LedgerModel model) {
			final AccountKey sender = payer(model, from, fee);
			final long amount = 1 + (long) (model.balanceOf(sender) * (percent / 100.0));

			return List.of(transfer(model, sender, to, amount, fee, Math.max(0, model.nonceOf(sender) + ahead)));
		}
	}

	/* Everything the sender holds, or one more than that */
	record Emptying(int from, int to, long fee, boolean over) implements Move {
		@Override
		public List<Transaction> on(LedgerModel model) {
			final AccountKey sender = payer(model, from, fee);
			final long rest = model.balanceOf(sender) - fee + (over ? 1 : 0);

			return List.of(transfer(model, sender, to, Math.max(1, rest), fee, model.nonceOf(sender)));
		}
	}

	record Claiming(int wallet, int to) implements Move {
		@Override
		public List<Transaction> on(LedgerModel model) {
			return List.of(pick(WALLETS, wallet).claim(pick(KEYS, to), model.chainId()));
		}
	}

	/* As many validators as have not voted on the candidate yet, and after them the first validator once more and a key
	   that is in no set */
	record Voting(int candidate, int voters, boolean pointless, int roundsAhead) implements Move {
		@Override
		public List<Transaction> on(LedgerModel model) {
			final AccountKey key = candidate < GRIDNODES.size() ? GRIDNODES.get(candidate)
				: FOUNDATION.getFirst();
			final Vote.Action action = model.validators().contains(key) == pointless ? Vote.Action.ADD
				: Vote.Action.REMOVE;

			final Stream<AccountKey> left = model.validators().stream()
				.filter(voter -> !model.hasVoted(voter, key));

			return Stream.concat(left, Stream.of(model.validators().getFirst(), ACCOUNTS.getFirst()))
				.limit(voters).<Transaction>map(voter -> Vote.signed(SEED_OF.get(voter), key, action,
					model.round() + roundsAhead, model.chainId())).toList();
		}
	}

	/* The block comes `millis` after the tip, or 1 ms before that after the start of a later round, so that 0 is
	   the last moment of the round before it. `absent` are the validators that do not sign, as far as a quorum can do
	   without them. */
	record Step(int rounds, int millis, int view, int viewsLater, List<Integer> absent, List<Move> moves) {
		Step and(Move move) {
			return new Step(rounds, millis, view, viewsLater, absent,
				Stream.concat(moves.stream(), Stream.of(move)).toList());
		}

		private long timeAfter(LedgerModel tip) {
			return rounds == 0 ? tip.time() + millis
				: GENESIS_TIME + (tip.round() + rounds) * ROUND + millis - 1;
		}

		private List<AccountKey> signers(LedgerModel tip) {
			final List<AccountKey> signers = new ArrayList<>(tip.validators());

			absent.stream().limit(signers.size() - LedgerModel.quorumOf(signers))
				.forEach(n -> signers.remove(n % signers.size()));
			return signers;
		}

		Draft after(LedgerModel tip) {
			final LedgerModel next = new LedgerModel(tip);
			final List<Transaction> offered = new ArrayList<>();
			final List<Transaction> taken = new ArrayList<>();

			next.open(timeAfter(tip));
			moves.stream().flatMap(move -> move.on(next).stream()).forEach(transaction -> {
				offered.add(transaction);

				if (next.takes(transaction)) {
					next.apply(transaction);
					taken.add(transaction);
				}
			});

			final Block block = Block.builder().height(next.height()).view(view).previousHash(tip.tipHash())
				.time(next.time()).stateRoot(next.root()).transactionRoot(Block.transactionRootOf(taken))
				.transactions(taken).proposer(tip.proposerIn(view)).lastCommit(tip.certificate())
				.certificate(new Certificate(view + viewsLater, List.of())).build();
			final Block signed = signed(block, signers(tip), tip.chainId());

			next.close(signed);
			return new Draft(tip, next, offered, signed);
		}
	}

	/* A block the model stands behind, with what was offered for it and the model before and after it */
	record Draft(LedgerModel before, LedgerModel after, List<Transaction> offered, Block block) {
		/* A block with nothing in it that nothing asks for is no block of the chain, however well it is made */
		boolean isWanted() {
			return !block.getTransactions().isEmpty() || before.mayBeEmptyAt(block.getTime());
		}

		<T extends Transaction> Stream<T> taken(Class<T> kind) {
			return block.getTransactions().stream().filter(kind::isInstance).map(kind::cast);
		}
	}

	/* A property fails when something it is about turns up in too few of its tries, or it could hold for want of
	   anything that can go wrong */
	static void require(String event, boolean seen, double leastPercentage) {
		final StatisticsCollector statistics = Statistics.label(event);

		statistics.collect(seen);
		statistics.coverage(coverage -> coverage.check(true).percentage(found -> found >= leastPercentage));
	}

	static Block signed(Block block, List<AccountKey> signers, byte[] chainId) {
		final int view = block.getCertificate().view();
		final byte[] hash = block.hash();

		return block.toBuilder().certificate(new Certificate(view, signers.stream()
			.map(signer -> new Endorsement(signer,
				Precommit.sign(SEED_OF.get(signer), chainId, block.getHeight(), view, hash)))
			.sorted(Comparator.comparing(Endorsement::signer)).toList())).build();
	}

	/* Chains that stay far below the largest supply, so a small mint always fits */
	static Arbitrary<LedgerScript> chainsWithRoom(int fewestSteps, int mostSteps) {
		return chains(Arbitraries.longs().between(-MOST_OWED, MOST_OWED), Arbitraries.longs().between(1, 1000),
			fewestSteps, mostSteps);
	}

	/* One chain in a few starts so close to the largest supply that a handful of mints reaches it, and one mint in many
	   takes any chain there at once */
	static Arbitrary<LedgerScript> chains(int fewestSteps, int mostSteps) {
		return chains(Arbitraries.frequencyOf(Tuple.of(2, Arbitraries.longs().between(-MOST_OWED, MOST_OWED)),
			Tuple.of(1, Arbitraries.just(Long.MAX_VALUE - WALLETS.size() * MOST_OWED))),
			Arbitraries.frequencyOf(Tuple.of(80, Arbitraries.longs().between(1, 1000)),
				Tuple.of(1, Arbitraries.longs().between(Long.MAX_VALUE - 5000, Long.MAX_VALUE))),
			fewestSteps, mostSteps);
	}

	private static Arbitrary<LedgerScript> chains(Arbitrary<Long> unlisted, Arbitrary<Long> amounts, int fewestSteps,
		int mostSteps) {
		return Combinators.combine(Arbitraries.integers().between(1, FOUNDATION.size()),
			Arbitraries.longs().between(0, MOST_OWED).list().ofSize(WALLETS.size()), unlisted,
			anyStep(amounts).list().ofMinSize(fewestSteps).ofMaxSize(mostSteps)).as(LedgerScript::new);
	}

	/* One step in five comes right at the tip or at the edge of a round, which any time would seldom hit */
	private static Arbitrary<Step> anyStep(Arbitrary<Long> amounts) {
		final Arbitrary<Integer> millis = Arbitraries.frequencyOf(
			Tuple.of(4, Arbitraries.integers().between(0, (int) ROUND / 4)),
			Tuple.of(1, Arbitraries.integers().between(0, 1)));

		return Combinators.combine(Arbitraries.frequency(Tuple.of(5, 0), Tuple.of(4, 1), Tuple.of(1, 2)),
			millis, Arbitraries.integers().between(0, 2),
			Arbitraries.integers().between(0, 1), Arbitraries.integers().between(0, 6).list().ofMaxSize(2),
			anyMove(amounts).list().ofMaxSize(12)).as(Step::new);
	}

	private static Arbitrary<Move> anyMove(Arbitrary<Long> amounts) {
		final Arbitrary<Integer> anyone = Arbitraries.integers().between(0, EVERYONE.size() - 1);
		final Arbitrary<Long> fees = Arbitraries.longs().between(0, 20);
		final Arbitrary<Boolean> seldom = Arbitraries.frequency(Tuple.of(9, false), Tuple.of(1, true));
		final Arbitrary<Integer> candidates = Arbitraries.frequency(Tuple.of(6, 0), Tuple.of(3, 1), Tuple.of(1, 2),
			Tuple.of(1, 3));

		return Arbitraries.frequencyOf(
			Tuple.of(8, Combinators.combine(anyone, amounts, seldom).as(Minting::new)),
			Tuple.of(10, Combinators.combine(anyone, anyone, Arbitraries.integers().between(0, 99), fees,
				Arbitraries.frequency(Tuple.of(18, 0), Tuple.of(1, 1), Tuple.of(1, -1))).as(Paying::new)),
			Tuple.of(3, Combinators.combine(anyone, anyone, fees, Arbitraries.of(true, false))
				.as(Emptying::new)),
			Tuple.of(3, Combinators.combine(anyone, anyone).as(Claiming::new)),
			Tuple.of(5, Combinators.combine(candidates, Arbitraries.integers().between(1, 6), seldom,
				Arbitraries.frequency(Tuple.of(20, 0), Tuple.of(1, 1))).as(Voting::new)));
	}
}
