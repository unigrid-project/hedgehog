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

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.experimental.Accessors;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;

/* The money rules of the ledger written down a second time, as plain maps and sums that take nothing from
   LedgerState. It says which transactions are good, what each of them moves and what the root of the state must be.
   Signatures and certificates are none of its business: whoever makes the blocks signs them. */
@Getter(AccessLevel.PACKAGE) @Accessors(fluent = true)
final class LedgerModel {
	private static final BigInteger LARGEST = BigInteger.valueOf(Long.MAX_VALUE);

	private final LedgerGenesis genesis;
	private final Map<LegacyAddress, Long> snapshot;
	private final Map<Address, Long> balances;
	private final Map<Address, Long> transfers;
	private final Map<Address, Long> mints;
	private final Map<LegacyAddress, AccountKey> claimers;
	private final Set<Reference> references;

	/* Who voted on a candidate in the round. What they voted for is to add a key that is not in the set, and to
	   remove one that is. */
	private final Map<AccountKey, Set<AccountKey>> voters = new TreeMap<>();
	private List<AccountKey> validators;
	private List<AccountKey> previousValidators;
	private long supply;
	private long unclaimed;
	private long pool;
	private long round;
	private long height;
	private long time;
	private byte[] tipHash;
	private Certificate certificate = Certificate.EMPTY;

	LedgerModel(LedgerGenesis genesis, Map<LegacyAddress, Long> snapshot) {
		this.genesis = genesis;
		this.snapshot = snapshot;
		balances = new TreeMap<>();
		transfers = new TreeMap<>();
		mints = new TreeMap<>();
		claimers = new TreeMap<>();
		references = new TreeSet<>();
		validators = genesis.getValidators().keys();
		previousValidators = validators;
		supply = genesis.getSnapshotTotal();
		unclaimed = supply;
		time = genesis.getTime();
		tipHash = genesis.chainId();
	}

	LedgerModel(LedgerModel other) {
		genesis = other.genesis;
		snapshot = other.snapshot;
		balances = new TreeMap<>(other.balances);
		transfers = new TreeMap<>(other.transfers);
		mints = new TreeMap<>(other.mints);
		claimers = new TreeMap<>(other.claimers);
		references = new TreeSet<>(other.references);
		other.voters.forEach((candidate, keys) -> voters.put(candidate, new TreeSet<>(keys)));
		validators = other.validators;
		previousValidators = other.previousValidators;
		supply = other.supply;
		unclaimed = other.unclaimed;
		pool = other.pool;
		round = other.round;
		height = other.height;
		time = other.time;
		tipHash = other.tipHash;
		certificate = other.certificate;
	}

	byte[] chainId() {
		return genesis.chainId();
	}

	long balanceOf(Address address) {
		return balances.getOrDefault(address, 0L);
	}

	long nonceOf(Address sender) {
		return transfers.getOrDefault(sender, 0L);
	}

	boolean isClaimed(Address address) {
		return claimers.containsKey(address);
	}

	boolean hasVoted(AccountKey voter, AccountKey candidate) {
		return voters.getOrDefault(candidate, Set.of()).contains(voter);
	}

	private long owedTo(LegacyAddress address) {
		return snapshot.getOrDefault(address, 0L);
	}

	/* The turn to propose moves one key on with every height and with every view of a height */
	AccountKey proposerIn(int view) {
		return validators.get((int) ((height + view) % validators.size()));
	}

	/* The fewest keys that are more than two thirds of the set */
	static int quorumOf(Collection<AccountKey> set) {
		int quorum = 1;

		while (3 * quorum <= 2 * set.size()) {
			quorum++;
		}

		return quorum;
	}

	private long roundOf(long blockTime) {
		return (blockTime - genesis.getTime()) / genesis.getRoundMillis();
	}

	/* Fees that wait and votes whose round is over are the two things a block may be made for alone */
	boolean mayBeEmptyAt(long blockTime) {
		return pool > 0 || (!voters.isEmpty() && roundOf(blockTime) > round);
	}

	void open(long blockTime) {
		previousValidators = validators;
		time = blockTime;
		height++;

		if (roundOf(blockTime) > round) {
			round = roundOf(blockTime);
			validators = votedSet();
			voters.clear();
		}

		dealOutTheFees();
	}

	private List<AccountKey> votedSet() {
		final List<AccountKey> passed = voters.keySet().stream()
			.filter(candidate -> voters.get(candidate).size() >= quorumOf(validators)).toList();

		return Stream.concat(validators.stream().filter(key -> !passed.contains(key)),
			passed.stream().filter(key -> !validators.contains(key))).toList();
	}

	/* One unit at a time to each signer of the block before, in their order, until there is none left */
	private void dealOutTheFees() {
		for (int unit = 0; pool > 0; unit++) {
			credit(certificate.endorsements().get(unit % certificate.endorsements().size()).signer(), 1);
			pool--;
		}
	}

	private void credit(Address to, long amount) {
		final Address holder = isClaimed(to) ? claimers.get(to) : to;

		balances.put(holder, balanceOf(holder) + amount);
	}

	boolean takes(Transaction transaction) {
		return switch (transaction) {
			case Mint mint -> !references.contains(mint.reference())
				&& sum(supply, mint.amount()).compareTo(LARGEST) <= 0;
			case Transfer transfer -> transfer.nonce() == nonceOf(transfer.sender())
				&& sum(transfer.amount(), transfer.fee())
					.compareTo(BigInteger.valueOf(balanceOf(transfer.sender()))) <= 0;
			case Claim claim -> takesClaimOf(claim.address());
			case Vote vote -> vote.round() == round && validators.contains(vote.voter())
				&& !hasVoted(vote.voter(), vote.candidate()) && isOpen(vote);
		};
	}

	private static BigInteger sum(long one, long other) {
		return BigInteger.valueOf(one).add(BigInteger.valueOf(other));
	}

	private boolean takesClaimOf(LegacyAddress address) {
		return !isClaimed(address) && owedTo(address) <= unclaimed && owedTo(address) + balanceOf(address) > 0;
	}

	private boolean isOpen(Vote vote) {
		final AccountKey candidate = vote.candidate();

		return vote.action() == Vote.Action.ADD ? !validators.contains(candidate)
			: validators.contains(candidate) && !genesis.getValidators().keys().contains(candidate);
	}

	void apply(Transaction transaction) {
		switch (transaction) {
			case Mint mint -> {
				credit(mint.recipient(), mint.amount());
				mints.merge(mint.recipient(), mint.amount(), Long::sum);
				supply += mint.amount();
				references.add(mint.reference());
			}
			case Transfer transfer -> {
				credit(transfer.sender(), -transfer.amount() - transfer.fee());
				credit(transfer.recipient(), transfer.amount());
				transfers.merge(transfer.sender(), 1L, Long::sum);
				pool += transfer.fee();
			}
			case Claim claim -> {
				final LegacyAddress address = claim.address();

				credit(claim.recipient(), owedTo(address) + balanceOf(address));
				balances.remove(address);
				claimers.put(address, claim.recipient());
				references.add(Reference.ofClaim(genesis.getSnapshotHash(), address));
				unclaimed -= owedTo(address);
			}
			case Vote vote -> voters.computeIfAbsent(vote.candidate(), any -> new TreeSet<>()).add(vote.voter());
		}
	}

	void close(Block block) {
		tipHash = block.hash();
		certificate = block.getCertificate();
	}

	byte[] root() {
		final List<byte[]> leaves = new ArrayList<>();

		leaves.add(leaf('H', Bytes.longBytes(height)));
		leaves.add(leaf('S', Bytes.longBytes(supply)));
		leaves.add(leaf('U', Bytes.longBytes(unclaimed)));
		leaves.add(leaf('P', Bytes.longBytes(pool)));
		balances.forEach((address, balance) -> leaves.add(leaf('A', address.encode(), Bytes.longBytes(balance),
			Bytes.longBytes(nonceOf(address)))));
		claimers.forEach((address, claimer) -> leaves.add(leaf('R', address.encode(), claimer.encode())));
		references.forEach(reference -> leaves.add(leaf('M', reference.bytes())));
		validators.forEach(key -> leaves.add(leaf('V', key.bytes())));
		previousValidators.forEach(key -> leaves.add(leaf('Q', key.bytes())));
		voters.forEach((candidate, keys) -> keys.forEach(voter -> leaves.add(leaf('T', candidate.bytes(),
			new byte[] { changeOf(candidate).wire() }, voter.bytes()))));
		return MerkleRoot.of(leaves);
	}

	private static byte[] leaf(char kind, byte[]... parts) {
		return Bytes.concat(new byte[] { (byte) kind }, Bytes.concat(parts));
	}

	private Vote.Action changeOf(AccountKey candidate) {
		return validators.contains(candidate) ? Vote.Action.REMOVE : Vote.Action.ADD;
	}

	/* The parts come before the root, so a failure names the part that is wrong. `everyone` is every address that
	   can hold anything in the test, so nothing the state holds is left out of the sum. */
	void assertHeldBy(LedgerState state, Collection<Address> everyone) {
		assertThat("height", state.height(), equalTo(height));
		assertThat("supply", state.supply(), equalTo(supply));
		assertThat("unclaimed", state.unclaimed(), equalTo(unclaimed));
		assertThat("pool", state.pool(), equalTo(pool));
		assertThat("balances", of(everyone, state::balanceOf), equalTo(of(everyone, this::balanceOf)));
		assertThat("what is held", LongStream.concat(LongStream.of(state.pool(), state.unclaimed()),
			everyone.stream().mapToLong(state::balanceOf)).sum(), equalTo(state.supply()));
		assertThat("accounts", state.accountCount(), equalTo(balances.size()));
		assertThat("minted to", of(everyone, state::mintedTo),
			equalTo(of(everyone, to -> mints.getOrDefault(to, 0L))));
		assertThat("references", references.stream().allMatch(state::hasMinted), is(true));
		assertPartiesHeldBy(state, everyone);
		assertChainHeldBy(state);
	}

	private void assertPartiesHeldBy(LedgerState state, Collection<Address> everyone) {
		final List<LegacyAddress> legacy = addresses(everyone, LegacyAddress.class);
		final List<AccountKey> keys = addresses(everyone, AccountKey.class);

		assertThat("nonces", of(keys, state::nonceOf), equalTo(of(keys, this::nonceOf)));
		assertThat("claimable", of(legacy, state::claimable),
			equalTo(of(legacy, address -> takesClaimOf(address) ? owedTo(address) + balanceOf(address) : 0)));
		assertThat("claimed", legacy.stream().filter(address -> state.claimedBy(address).isPresent())
			.collect(Collectors.toMap(Function.identity(), address -> state.claimedBy(address).orElseThrow())),
			equalTo(claimers));
		assertThat("votes", of(keys, key -> (long) state.votesFor(key, changeOf(key))),
			equalTo(of(keys, key -> (long) voters.getOrDefault(key, Set.of()).size())));
	}

	private void assertChainHeldBy(LedgerState state) {
		assertThat("tip", state.tipHash(), equalTo(tipHash));
		assertThat("time", state.tipTime(), equalTo(time));
		assertThat("round", state.round(), equalTo(round));
		assertThat("certificate", state.tipCertificate(), equalTo(certificate));
		assertThat("validators", state.validators().keys(), equalTo(validators));
		assertThat("validators before", state.previousValidators().keys(), equalTo(previousValidators));
		assertThat("root", state.stateRoot(), equalTo(root()));
	}

	private static <A extends Address> List<A> addresses(Collection<Address> all, Class<A> kind) {
		return all.stream().filter(kind::isInstance).map(kind::cast).toList();
	}

	private static <A extends Address> Map<A, Long> of(Collection<A> addresses, Function<A, Long> amount) {
		return addresses.stream().collect(Collectors.toMap(Function.identity(), amount));
	}
}
