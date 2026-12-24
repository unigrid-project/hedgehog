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

import java.util.List;
import java.util.Random;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Builders;
import net.jqwik.api.Combinators;
import net.jqwik.api.RandomDistribution;

/* Structurally valid values made of random bytes; their signatures do not verify. Every number spans all that its
   field may hold, because a codec that drops the upper half of a field still reads every small number back. */
final class CodecFixtures {
	static final int LAST_COMMIT_ENDORSEMENTS = 2;
	private static final int GENERATOR_SIZE = 1000;

	private CodecFixtures() {
		/* Static helpers only */
	}

	static byte[] random(Random random, int size) {
		final byte[] bytes = new byte[size];

		random.nextBytes(bytes);
		return bytes;
	}

	/* The bytes of a key, a hash or a signature mean nothing one by one, so they are not shrunk */
	static Arbitrary<byte[]> bytes(int size) {
		return Arbitraries.randomValue(random -> random(random, size));
	}

	/* Half of the numbers are an end of the range or 1. The others are spread evenly, or most would be small. */
	static Arbitrary<Long> longsFrom(long least) {
		return Arbitraries.oneOf(Arbitraries.of(least, 1L, Long.MAX_VALUE),
			Arbitraries.longs().between(least, Long.MAX_VALUE).withDistribution(RandomDistribution.uniform()));
	}

	static Arbitrary<Integer> views() {
		return Arbitraries.oneOf(Arbitraries.of(0, 1, Integer.MAX_VALUE),
			Arbitraries.integers().between(0, Integer.MAX_VALUE).withDistribution(RandomDistribution.uniform()));
	}

	/* A block takes any height and any time, below 0 too: whether they are right is for the ledger to say */
	private static Arbitrary<Long> anyLongs() {
		return Arbitraries.oneOf(Arbitraries.of(0L, 1L, Long.MIN_VALUE, Long.MAX_VALUE),
			Arbitraries.longs().withDistribution(RandomDistribution.uniform()));
	}

	static Arbitrary<AccountKey> accounts() {
		return bytes(AccountKey.SIZE).map(AccountKey::new);
	}

	private static Arbitrary<Address> addresses() {
		return Arbitraries.oneOf(accounts(), bytes(LegacyAddress.SIZE).map(LegacyAddress::new));
	}

	static Arbitrary<Mint> mints() {
		return Combinators.combine(addresses(), longsFrom(1), bytes(Reference.SIZE).map(Reference::new))
			.as(Mint::new);
	}

	static Arbitrary<Vote> votes() {
		return Combinators.combine(accounts(), accounts(), Arbitraries.of(Vote.Action.class), longsFrom(0),
			bytes(Ed25519.SIGNATURE_SIZE)).as(Vote::new);
	}

	private static Arbitrary<byte[]> publicKeys(boolean compressed) {
		final Arbitrary<Integer> prefixes = compressed ? Arbitraries.of(2, 3) : Arbitraries.just(4);
		final int size = compressed ? LegacySignature.COMPRESSED_KEY_SIZE : LegacySignature.UNCOMPRESSED_KEY_SIZE;

		return Combinators.combine(prefixes, bytes(size - 1))
			.as((prefix, coordinates) -> Bytes.concat(new byte[] { prefix.byteValue() }, coordinates));
	}

	static Arbitrary<Claim> claims(boolean compressed) {
		return Combinators.combine(publicKeys(compressed), accounts(), bytes(LegacySignature.SIZE)).as(Claim::new);
	}

	static Arbitrary<Claim> claims() {
		return Arbitraries.oneOf(claims(true), claims(false));
	}

	static Arbitrary<Transfer> transfers() {
		return Combinators.combine(accounts(), addresses(), longsFrom(1), longsFrom(0), longsFrom(0),
			bytes(Ed25519.SIGNATURE_SIZE)).as(Transfer::new);
	}

	static Arbitrary<Transaction> transactions() {
		return Arbitraries.oneOf(mints(), votes(), claims(), transfers());
	}

	private static Arbitrary<Endorsement> endorsements() {
		return Combinators.combine(accounts(), bytes(Ed25519.SIGNATURE_SIZE)).as(Endorsement::new);
	}

	private static Arbitrary<Certificate> certificates(Arbitrary<List<Endorsement>> endorsements) {
		return Combinators.combine(views(), endorsements).as(Certificate::new);
	}

	static Arbitrary<Certificate> certificates(int maxEndorsements) {
		return certificates(endorsements().list().ofMaxSize(maxEndorsements));
	}

	private static Arbitrary<Block> blocks(Arbitrary<List<Transaction>> transactions,
		Arbitrary<Certificate> certificates, Arbitrary<Certificate> lastCommits) {
		return Builders.withBuilder(Block::builder)
			.use(anyLongs()).in(Block.BlockBuilder::height)
			.use(views()).in(Block.BlockBuilder::view)
			.use(bytes(Digests.HASH_SIZE)).in(Block.BlockBuilder::previousHash)
			.use(anyLongs()).in(Block.BlockBuilder::time)
			.use(bytes(Digests.HASH_SIZE)).in(Block.BlockBuilder::stateRoot)
			.use(bytes(Digests.HASH_SIZE)).in(Block.BlockBuilder::transactionRoot)
			.use(transactions).in(Block.BlockBuilder::transactions)
			.use(accounts()).in(Block.BlockBuilder::proposer)
			.use(certificates).in(Block.BlockBuilder::certificate)
			.use(lastCommits).in(Block.BlockBuilder::lastCommit)
			.build(Block.BlockBuilder::build);
	}

	static Arbitrary<Block> blocks(int maxTransactions, int maxEndorsements) {
		return blocks(transactions().list().ofMaxSize(maxTransactions), certificates(maxEndorsements),
			certificates(maxEndorsements));
	}

	/* The one value that the state of the random source leads to, for a test that needs the same value twice */
	private static <T> T one(Arbitrary<T> values, Random random) {
		return values.generator(GENERATOR_SIZE).next(random).value();
	}

	static AccountKey account(Random random) {
		return one(accounts(), random);
	}

	static Mint mint(Random random) {
		return one(mints(), random);
	}

	static Vote vote(Random random) {
		return one(votes(), random);
	}

	static Claim claim(Random random, boolean compressed) {
		return one(claims(compressed), random);
	}

	static Transfer transfer(Random random) {
		return one(transfers(), random);
	}

	static Transaction transaction(Random random) {
		return one(transactions(), random);
	}

	static Block block(Random random, int transactions, int endorsements) {
		return one(blocks(transactions().list().ofSize(transactions),
			certificates(endorsements().list().ofSize(endorsements)),
			certificates(endorsements().list().ofSize(LAST_COMMIT_ENDORSEMENTS))), random);
	}
}
