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

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.stream.IntStream;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.Tuple;
import net.jqwik.api.constraints.Size;
import net.jqwik.api.statistics.Statistics;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.unigrid.hedgehog.ledger.Expect.assertThrows;

/* What every codec of the ledger promises, whatever it encodes: the bytes give back the value, no byte may be missing
   or left over, and a value has one spelling only. Hashes, signatures and the search for duplicates all work on the
   bytes, so a second spelling would make two things of one. */
public class CodecContractTest {
	private static final int MAX_TRANSACTIONS = 2;
	private static final int MAX_ENDORSEMENTS = 2;
	private static final int MAX_PROOF = 3;
	private static final int MAX_BATCH = 3;
	private static final int HEAD_SIZE = 16;
	private static final String READ = "read";
	private static final String REFUSED = "refused";

	private record Codec<T>(String name, Arbitrary<? extends T> values, Function<T, byte[]> encoder,
		Function<byte[], T> decoder) {
		Arbitrary<Sample<?>> samples() {
			return values.map(value -> new Sample<>(this, value));
		}

		@Override
		public String toString() {
			return name;
		}
	}

	private record Sample<T>(Codec<T> codec, T value) {
		byte[] encoded() {
			return codec.encoder().apply(value);
		}
	}

	private record Change(int position, byte value) { }

	private static List<Codec<?>> codecs() {
		final Arbitrary<Block> blocks = CodecFixtures.blocks(MAX_TRANSACTIONS, MAX_ENDORSEMENTS);
		final Arbitrary<Block> small = CodecFixtures.blocks(1, 1);

		return List.of(
			new Codec<>("transaction", CodecFixtures.transactions(), Transaction::encode, WireCodec::decodeTransaction),
			new Codec<>("block", blocks, BlockCodec::encode, BlockCodec::decode),
			new Codec<>("ballot", CodecFixtures.ballots(), WireCodec::encodeMessage, WireCodec::decodeMessage),
			new Codec<>("proposal", CodecFixtures.proposals(small, MAX_PROOF), WireCodec::encodeMessage,
				WireCodec::decodeMessage),
			new Codec<>("decision", small.map(Decision::new), WireCodec::encodeMessage, WireCodec::decodeMessage),
			new Codec<>("status", CodecFixtures.statuses(), WireCodec::encode, WireCodec::decodeStatus),
			new Codec<>("block request", CodecFixtures.blockRequests(), WireCodec::encode,
				WireCodec::decodeBlockRequest),
			new Codec<>("batch", CodecFixtures.batches(small, MAX_BATCH), WireCodec::encode,
				WireCodec::decodeBlockBatch),
			new Codec<>("heartbeat", CodecFixtures.heartbeats(), WireCodec::encode, WireCodec::decodeHeartbeat),
			new Codec<>("sign state", CodecFixtures.signStates(small, MAX_PROOF), SignState::encode,
				data -> SignState.decode(data, MAX_PROOF)));
	}

	/* The fixtures mix in the ends of every range on their own; the edge cases of jqwik would be sign states mostly */
	@Provide
	private static Arbitrary<Sample<?>> samples() {
		return Arbitraries.of(codecs()).flatMap(Codec::samples).withoutEdgeCases();
	}

	/* Half of the damage goes to the first bytes, where the kinds, the flags and the counts are, and half of it is
	   one of the small numbers that these hold */
	@Provide
	private static Arbitrary<List<Change>> changes() {
		final Arbitrary<Integer> positions = Arbitraries.oneOf(Arbitraries.integers().between(0, HEAD_SIZE - 1),
			Arbitraries.integers().between(0, Integer.MAX_VALUE));
		final Arbitrary<Byte> values = Arbitraries.oneOf(Arbitraries.bytes().between((byte) 0, (byte) 5),
			Arbitraries.bytes());

		return Combinators.combine(positions, values).as(Change::new).list().ofMinSize(1).ofMaxSize(3);
	}

	@Provide
	private static Arbitrary<Integer> losses() {
		return Arbitraries.frequencyOf(Tuple.of(3, Arbitraries.just(0)),
			Tuple.of(1, Arbitraries.integers().between(1, 600)));
	}

	private static byte[] damaged(byte[] encoded, List<Change> changes, int lost) {
		final byte[] data = encoded.clone();

		changes.forEach(change -> data[change.position() % data.length] = change.value());
		return Arrays.copyOf(data, Math.max(0, data.length - lost));
	}

	/* Whether the bytes are read at all; if they are, what they are read as is written as the very same bytes */
	private static <T> boolean isReadAsWritten(Codec<T> codec, byte[] data) {
		final T value;

		try {
			value = codec.decoder().apply(data);
		} catch (IllegalArgumentException refused) {
			assertThat(refused.getMessage().isEmpty(), is(false));
			return false;
		}

		final byte[] written = codec.encoder().apply(value);

		if (!Arrays.equals(written, data)) {
			throw new AssertionError("The " + codec + " " + Bytes.hex(data) + " is read as a value that is written "
				+ Bytes.hex(written));
		}

		return true;
	}

	private static void assertRefused(Codec<?> codec, byte[] data) {
		assertThrows(IllegalArgumentException.class, () -> codec.decoder().apply(data));
	}

	private static <T> void assertRoundTrip(Sample<T> sample) {
		final byte[] encoded = sample.encoded();
		final T decoded = sample.codec().decoder().apply(encoded);

		assertThat(decoded, equalTo(sample.value()));
		assertThat(sample.codec().encoder().apply(decoded), equalTo(encoded));
	}

	@Property(tries = 1000)
	public void shouldReadBackWhatItWrote(@ForAll("samples") Sample<?> sample) {
		assertRoundTrip(sample);
		Statistics.collect(sample.codec().name());
		Statistics.coverage(coverage -> codecs()
			.forEach(codec -> coverage.check(codec.name()).count(samples -> samples >= 50)));
	}

	@Property(tries = 300)
	public void shouldRefuseEveryTruncation(@ForAll("samples") Sample<?> sample) {
		final byte[] encoded = sample.encoded();

		IntStream.range(0, encoded.length).forEach(cut -> assertRefused(sample.codec(), Arrays.copyOf(encoded, cut)));
	}

	/* Any bytes and as many zeros: a codec that takes zeros for padding still refuses nearly every other byte */
	@Property(tries = 500)
	public void shouldRefuseTrailingBytes(@ForAll("samples") Sample<?> sample,
		@ForAll @Size(min = 1, max = 8) byte[] extra) {
		final byte[] encoded = sample.encoded();

		assertRefused(sample.codec(), Bytes.concat(encoded, extra));
		assertRefused(sample.codec(), Arrays.copyOf(encoded, encoded.length + extra.length));
	}

	/* Every bit in turn, and one value in the place of every byte */
	@Property(tries = 50)
	public void shouldNotReadASecondSpellingAfterAnyChangeOfOneByte(@ForAll("samples") Sample<?> sample,
		@ForAll byte value) {
		final byte[] encoded = sample.encoded();

		for (int position = 0; position < encoded.length; position++) {
			final byte[] data = encoded.clone();

			for (int bit = 0; bit < Byte.SIZE; bit++) {
				data[position] = (byte) (encoded[position] ^ 1 << bit);
				isReadAsWritten(sample.codec(), data);
			}

			data[position] = value;
			isReadAsWritten(sample.codec(), data);
		}
	}

	@Property(tries = 3000)
	public void shouldNotReadASecondSpellingAfterSeveralChanges(@ForAll("samples") Sample<?> sample,
		@ForAll("changes") List<Change> changes, @ForAll("losses") int lost) {
		final boolean read = isReadAsWritten(sample.codec(), damaged(sample.encoded(), changes, lost));

		Statistics.collect(read ? READ : REFUSED);
		Statistics.coverage(coverage -> {
			coverage.check(READ).percentage(share -> share > 20);
			coverage.check(REFUSED).percentage(share -> share > 20);
		});
	}

	@Property(tries = 100)
	public void shouldNotReadASecondSpellingInAnyBytes(@ForAll @Size(max = 600) byte[] data) {
		codecs().forEach(codec -> isReadAsWritten(codec, data));
	}
}
