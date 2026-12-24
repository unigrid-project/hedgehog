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

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.EdgeCasesMode;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.unigrid.hedgehog.ledger.Expect.assertThrows;

public class BlockLogTest {
	/* Blocks of different sizes, the first with no transaction and no endorsement */
	private static final List<Block> BLOCKS = IntStream.range(0, 6)
		.mapToObj(n -> CodecFixtures.block(new Random(n), n, n / 2)).toList();

	private static Block block(int n) {
		return CodecFixtures.block(new Random(n), 2, 2);
	}

	private static Path logIn(FileSystem fileSystem) {
		return fileSystem.getPath("/data/ledger/blocks.log");
	}

	private static void append(Path file, Block... blocks) throws IOException {
		try (BlockLog log = BlockLog.open(file)) {
			for (final Block block : blocks) {
				log.append(block);
			}
		}
	}

	private static List<Block> read(Path file) throws IOException {
		try (BlockLog log = BlockLog.open(file)) {
			return log.blocks();
		}
	}

	private static void truncate(Path file, long size) throws IOException {
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
			channel.truncate(size);
		}
	}

	private static void flipBit(Path file, long offset) throws IOException {
		final byte[] bytes = Files.readAllBytes(file);

		bytes[(int) offset] ^= 1;
		Files.write(file, bytes);
	}

	private static long recordSize(Block block) {
		return BlockLog.RECORD_HEADER + BlockCodec.encode(block).length;
	}

	private static void appendBytes(Path file, byte[] bytes) throws IOException {
		Files.write(file, bytes, StandardOpenOption.APPEND);
	}

	@Example
	public void shouldStartEmptyAndCreateItsDirectory() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			assertThat(read(logIn(fileSystem)), empty());
			assertThat(Files.exists(logIn(fileSystem)), equalTo(true));
		}
	}

	@Example
	public void shouldReadBackWhatWasAppended() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			append(logIn(fileSystem), block(1), block(2), block(3));
			assertThat(read(logIn(fileSystem)), equalTo(List.of(block(1), block(2), block(3))));
		}
	}

	@Example
	public void shouldKeepAppendingAcrossReopens() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			append(logIn(fileSystem), block(1));
			append(logIn(fileSystem), block(2));
			assertThat(read(logIn(fileSystem)), equalTo(List.of(block(1), block(2))));
		}
	}

	@Example
	public void shouldListBlocksAppendedAfterOpening() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix());
			BlockLog log = BlockLog.open(logIn(fileSystem))) {
			log.append(block(1));
			assertThat(log.blocks(), equalTo(List.of(block(1))));
		}
	}

	@Example
	public void shouldGiveARangeOfBlocksByPositionAndStopAtTheEnd() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix());
			BlockLog log = BlockLog.open(logIn(fileSystem))) {
			assertThat(log.range(0, 3), empty());

			for (int n = 1; n <= 4; n++) {
				log.append(block(n));
			}

			assertThat(log.range(0, 2), equalTo(List.of(block(1), block(2))));
			assertThat(log.range(2, 10), equalTo(List.of(block(3), block(4))));
			assertThat(log.range(3, 1), equalTo(List.of(block(4))));
			assertThat(log.range(4, 1), empty());
			assertThat(log.range(Long.MAX_VALUE, Integer.MAX_VALUE), empty());
			assertThat(log.range(1, Integer.MAX_VALUE), equalTo(List.of(block(2), block(3), block(4))));
		}
	}

	/* A log of some of the blocks, by their number, and an offset in its file where it is damaged */
	private record Damage(List<Integer> blocks, long offset) {
		/* Where each record starts, and where the last one ends */
		private List<Long> bounds() {
			return IntStream.rangeClosed(0, blocks.size())
				.mapToObj(count -> written().stream().limit(count).mapToLong(BlockLogTest::recordSize).sum())
				.toList();
		}

		private List<Block> written() {
			return blocks.stream().map(BLOCKS::get).toList();
		}
	}

	/* One half of the offsets lies in or right before the header of a record, or at the end of the file */
	private static Arbitrary<Damage> damages(int leastBlocks, int pastTheLastByte) {
		return Arbitraries.integers().between(0, BLOCKS.size() - 1).list().ofMinSize(leastBlocks).ofMaxSize(5)
			.flatMap(blocks -> {
				final List<Long> bounds = new Damage(blocks, 0).bounds();
				final long last = bounds.getLast() - 1 + pastTheLastByte;
				final Arbitrary<Long> inAHeader = Combinators.combine(Arbitraries.of(bounds),
					Arbitraries.longs().between(-1, BlockLog.RECORD_HEADER)).as(Long::sum)
					.map(offset -> Math.clamp(offset, 0, last));

				return Arbitraries.oneOf(Arbitraries.longs().between(0, last), inAHeader)
					.map(offset -> new Damage(blocks, offset));
			});
	}

	@Provide
	Arbitrary<Damage> cuts() {
		return damages(0, 1);
	}

	@Provide
	Arbitrary<Damage> flips() {
		return damages(1, 0);
	}

	/* A crash during an append can cut the last record anywhere, and what the earlier appends forced to disk stays */
	@Property(tries = 1000, edgeCases = EdgeCasesMode.NONE)
	public void shouldKeepTheWholeRecordsAndAppendBehindThemWhereverTheLogIsCut(@ForAll("cuts") Damage cut)
		throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			final Path file = logIn(fileSystem);
			final int whole = (int) cut.bounds().stream().filter(bound -> bound <= cut.offset()).count() - 1;

			append(file, cut.written().toArray(Block[]::new));
			truncate(file, cut.offset());

			assertKeepsAndTakesMore(file, cut, whole);
		}
	}

	/* The same log goes on after it was repaired, as a node does that starts again */
	private static void assertKeepsAndTakesMore(Path file, Damage damage, int whole) throws IOException {
		final List<Block> kept = new ArrayList<>(damage.written().subList(0, whole));

		try (BlockLog log = BlockLog.open(file)) {
			assertThat(log.blocks(), equalTo(kept));
			assertThat(Files.size(file), equalTo(damage.bounds().get(whole)));
			log.append(block(4));
		}

		kept.add(block(4));
		assertThat(read(file), equalTo(kept));
	}

	/* Only what a torn write can look like is dropped: a last record with a sound length and other data. A damaged length
	   says nothing of what follows it, and a record with others after it was once stored whole. */
	@Property(tries = 1000, edgeCases = EdgeCasesMode.NONE)
	public void shouldRefuseTheLogOrDropItsLastRecordWhateverBitIsFlipped(@ForAll("flips") Damage flip,
		@ForAll @IntRange(max = 7) int bit) throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			final Path file = logIn(fileSystem);
			final int earlier = flip.blocks().size() - 1;

			append(file, flip.written().toArray(Block[]::new));

			final byte[] damaged = Files.readAllBytes(file);

			damaged[(int) flip.offset()] ^= (byte) (1 << bit);
			Files.write(file, damaged);

			if (flip.offset() >= flip.bounds().get(earlier) + 2 * Integer.BYTES) {
				assertKeepsAndTakesMore(file, flip, earlier);
			} else {
				assertThrows(CorruptLogException.class, () -> BlockLog.open(file));
				assertThat(Arrays.equals(Files.readAllBytes(file), damaged), is(true));
			}
		}
	}

	/* These bytes are not the start of any record, as those of a cut one are */
	@Example
	public void shouldTreatAShortGarbageTailAsATornWrite() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			append(logIn(fileSystem), block(1));
			appendBytes(logIn(fileSystem), new byte[] { 0x7f, 1, 2 });
			assertThat(read(logIn(fileSystem)), equalTo(List.of(block(1))));
		}
	}

	@Example
	public void shouldRefuseARecordThatChecksOutButDoesNotDecode() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			Files.createDirectories(logIn(fileSystem).getParent());
			Files.write(logIn(fileSystem), BlockLog.encodeRecord(new byte[10]));

			assertThrows(CorruptLogException.class, () -> BlockLog.open(logIn(fileSystem)));
		}
	}

	/* A write that fails half way must not leave its half record behind for the next append to write after */
	@Example
	public void shouldRollBackAPartlyWrittenRecordAndKeepGoing() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			final Path file = logIn(fileSystem);

			Files.createDirectories(file.getParent());

			final FlakyChannel channel = new FlakyChannel(FileChannel.open(file, StandardOpenOption.READ,
				StandardOpenOption.WRITE, StandardOpenOption.CREATE));

			try (BlockLog log = BlockLog.over(channel)) {
				log.append(block(1));
				channel.failNextWriteAfter(20);
				assertThrows(IOException.class, () -> log.append(block(2)));
				assertThat(log.blocks(), equalTo(List.of(block(1))));
				log.append(block(3));
			}

			assertThat(read(file), equalTo(List.of(block(1), block(3))));
		}
	}

	/* Filesystems often extend a file with zeros when the machine goes down during a write */
	@Example
	public void shouldTreatAZeroFilledTailAsATornWrite() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			append(logIn(fileSystem), block(1));
			appendBytes(logIn(fileSystem), new byte[5000]);
			assertThat(read(logIn(fileSystem)), equalTo(List.of(block(1))));
			assertThat(Files.size(logIn(fileSystem)), equalTo(recordSize(block(1))));
		}
	}

	/* A flipped bit in a length field in the middle must not read as a cut-off tail that erases what follows */
	@Example
	public void shouldRefuseACorruptedLengthBeforeTheLastRecord() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			append(logIn(fileSystem), block(1), block(2), block(3));

			final long sizeBefore = Files.size(logIn(fileSystem));

			flipBit(logIn(fileSystem), recordSize(block(1)) + 3);
			assertThrows(CorruptLogException.class, () -> BlockLog.open(logIn(fileSystem)));
			flipBit(logIn(fileSystem), recordSize(block(1)) + 3);
			flipBit(logIn(fileSystem), recordSize(block(1)));
			assertThrows(CorruptLogException.class, () -> BlockLog.open(logIn(fileSystem)));
			assertThat(Files.size(logIn(fileSystem)), equalTo(sizeBefore));
		}
	}

	@Example
	public void shouldRefuseALengthBeyondTheLargestBlock() throws IOException {
		try (FileSystem fileSystem = Jimfs.newFileSystem(Configuration.unix())) {
			append(logIn(fileSystem), block(1));
			appendBytes(logIn(fileSystem), BlockLog.recordHeader(BlockLog.MAX_RECORD + 1, 0));
			appendBytes(logIn(fileSystem), new byte[100]);
			assertThrows(CorruptLogException.class, () -> BlockLog.open(logIn(fileSystem)));
		}
	}
}
