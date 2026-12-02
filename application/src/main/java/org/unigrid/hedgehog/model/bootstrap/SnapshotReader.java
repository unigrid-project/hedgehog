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

package org.unigrid.hedgehog.model.bootstrap;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/*
   Answers balance and history questions straight out of the memory-mapped file. The address table is
   sorted, so a lookup is a binary search over a section small enough to stay in cache, and an address's
   entries are contiguous, so its history is a single sequential read.
*/
public final class SnapshotReader {
	private final ByteBuffer header;
	private final SnapshotHeader fields;
	private final ByteBuffer addresses;
	private final ByteBuffer blockTimes;
	private final ByteBuffer entries;
	private final ByteBuffer transactions;
	private final int addressCount;
	private final SignatureStatus signature;

	private SnapshotReader(FileChannel channel, Layout layout, SignatureStatus signature) throws IOException {
		this.header = layout.header();
		this.fields = layout.fields();
		this.addressCount = layout.addressCount();
		this.addresses = layout.addresses().map(channel);
		this.blockTimes = layout.blockTimes().map(channel);
		this.entries = layout.entries().map(channel);
		this.transactions = layout.transactions().map(channel);
		this.signature = signature;
	}

	/* Nothing of a file that is refused is mapped: Windows replaces no file while a mapping of it lives, which is
	   until the garbage collector frees the buffer, and the snapshot of the release is fetched over a refused one.
	   The tables are mapped from the channel that the header was read from, whatever is at the path by then. */
	public static SnapshotReader open(Path path) throws IOException {
		try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
			final Layout layout = Layout.of(channel, path);
			final SignatureStatus status = SnapshotSignature.read(path).getStatus();

			if (status == SignatureStatus.INVALID || status == SignatureStatus.MALFORMED) {
				throw new IOException("The snapshot at " + path + " has a signature that does not "
					+ "verify against any trusted key and will not be used");
			}

			return new SnapshotReader(channel, layout, status);
		}
	}

	public SnapshotInfo getInfo() {
		return fields.info().signature(signature).build();
	}

	public int tipHeight() {
		return header.getInt(SnapshotFormat.TIP_HEIGHT_OFFSET);
	}

	/* Block times are unsigned seconds, which is why the conversion goes through a long */
	public long tipTimeMillis() {
		return TimeUnit.SECONDS.toMillis(Integer.toUnsignedLong(
			blockTimes.getInt(tipHeight() * SnapshotFormat.BLOCK_TIME_RECORD_SIZE)));
	}

	/* The balance in units of 1e-8 coins, 0 for a hash that is not in the table */
	public long balanceUnits(byte[] addressHash) {
		final int record = find(addressHash);

		return record < 0 ? 0 : balanceAt(record);
	}

	public long totalBalance() {
		long total = 0;

		for (int record = 0; record < addressCount; record++) {
			total += balanceAt(record);
		}

		return total;
	}

	public Optional<AddressBalance> balanceOf(String address) {
		final int record = find(LegacyAddress.decode(address));

		if (record < 0) {
			return Optional.empty();
		}

		return Optional.of(AddressBalance.builder().address(address)
			.balance(Coin.toDecimal(balanceAt(record)))
			.transactionCount(entryCountAt(record)).build());
	}

	public List<AddressTransaction> transactionsOf(String address, int offset, int limit) {
		final int record = find(LegacyAddress.decode(address));

		if (record < 0) {
			return List.of();
		}

		final int clampedOffset = Math.max(0, offset);
		final int available = Math.max(0, entryCountAt(record) - clampedOffset);
		final int count = Math.max(0, Math.min(limit, available));
		final List<AddressTransaction> result = new ArrayList<>(count);

		for (int i = 0; i < count; i++) {
			result.add(transactionAt(firstEntryAt(record) + clampedOffset + i));
		}

		return result;
	}

	/** Read once, as the file is frozen and a replaced file gets a reader of its own, so an index never changes. */
	public int addressCount() {
		return addressCount;
	}

	/** Empty for any index outside the table, negative or past the end, so that no caller needs a check of its own. */
	public Optional<Holder> holderAt(int index) {
		if (index < 0 || index >= addressCount()) {
			return Optional.empty();
		}

		return Optional.of(holder(index));
	}

	/** Bounded like the history of an address, so that a client pages through both the same way. */
	public List<Holder> holders(int offset, int limit) {
		final int first = Math.max(0, offset);
		final int count = Math.max(0, Math.min(limit, addressCount() - first));

		return IntStream.range(first, first + count).mapToObj(this::holder).toList();
	}

	/* The record's number is its index, and its hash turns back into the address the chain knew it by */
	private Holder holder(int record) {
		return new Holder(record, LegacyAddress.encode(hashAt(record)), Coin.toDecimal(balanceAt(record)),
			entryCountAt(record));
	}

	private AddressTransaction transactionAt(int entry) {
		final int base = entry * SnapshotFormat.ENTRY_RECORD_SIZE;
		final int height = entries.getInt(base + SnapshotFormat.ENTRY_HEIGHT_OFFSET);
		final byte[] identifier = new byte[Hashing.HASH_SIZE];

		transactions.duplicate()
			.position(entries.getInt(base + SnapshotFormat.ENTRY_TRANSACTION_OFFSET) * Hashing.HASH_SIZE)
			.get(identifier);

		return AddressTransaction.builder().transaction(BlockParser.toDisplayString(identifier))
			.time(Instant.ofEpochSecond(Integer.toUnsignedLong(blockTimes.getInt(height * Integer.BYTES))))
			.height(height).amount(Coin.toDecimal(entries.getLong(base + SnapshotFormat.ENTRY_AMOUNT_OFFSET)))
			.kind(EntryKind.of(entries.get(base + SnapshotFormat.ENTRY_KIND_OFFSET))).build();
	}

	private int find(byte[] addressHash) {
		int low = 0;
		int high = addressCount - 1;

		while (low <= high) {
			final int middle = (low + high) >>> 1;
			final int comparison = Arrays.compareUnsigned(hashAt(middle), addressHash);

			if (comparison < 0) {
				low = middle + 1;
			} else if (comparison > 0) {
				high = middle - 1;
			} else {
				return middle;
			}
		}

		return -1;
	}

	private byte[] hashAt(int record) {
		final byte[] hash = new byte[Hashing.ADDRESS_HASH_SIZE];

		addresses.duplicate().position(record * SnapshotFormat.ADDRESS_RECORD_SIZE).get(hash);
		return hash;
	}

	private long balanceAt(int record) {
		return addresses.getLong(record * SnapshotFormat.ADDRESS_RECORD_SIZE
			+ SnapshotFormat.ADDRESS_BALANCE_OFFSET);
	}

	private int firstEntryAt(int record) {
		return addresses.getInt(record * SnapshotFormat.ADDRESS_RECORD_SIZE
			+ SnapshotFormat.ADDRESS_FIRST_ENTRY_OFFSET);
	}

	private int entryCountAt(int record) {
		return addresses.getInt(record * SnapshotFormat.ADDRESS_RECORD_SIZE
			+ SnapshotFormat.ADDRESS_ENTRY_COUNT_OFFSET);
	}

	private static long nonNegative(String field, long value) throws IOException {
		if (value < 0) {
			throw new IOException("Snapshot " + field + " is negative: " + value);
		}

		return value;
	}

	/* The header is untrusted: a count or an offset that is negative, or a table that does not fit in the file,
	   is refused as a damaged file, as mapping it would fail in other ways than an I/O error */
	private static Region region(FileChannel channel, String table, long offset, long count, int recordSize)
		throws IOException {

		nonNegative(table + " offset", offset);

		if (count > Integer.MAX_VALUE / recordSize) {
			throw new IOException("Snapshot " + table + " at " + offset + " is larger than 2 GiB");
		}

		final long size = count * recordSize;

		if (size > channel.size() - offset) {
			throw new IOException("Snapshot " + table + " at " + offset + " runs past the end of the file");
		}

		return new Region(table, offset, size);
	}

	/* The header, read into memory, and where it says the tables are, each checked against the file */
	private record Layout(ByteBuffer header, SnapshotHeader fields, int addressCount, Region addresses,
		Region blockTimes, Region entries, Region transactions) {

		static Layout of(FileChannel channel, Path path) throws IOException {
			final ByteBuffer header = region(channel, "header", 0, SnapshotFormat.HEADER_SIZE, 1).read(channel);
			final SnapshotHeader fields = SnapshotHeader.of(header, path).verifyFormat();

			final int addressCount = (int) nonNegative("address count",
				header.getInt(SnapshotFormat.ADDRESS_COUNT_OFFSET));
			final long entryCount = nonNegative("entry count",
				header.getLong(SnapshotFormat.ENTRY_COUNT_OFFSET));
			final long transactionCount = nonNegative("transaction count",
				header.getLong(SnapshotFormat.TRANSACTION_COUNT_OFFSET));
			final long blockTimeCount = nonNegative("tip height",
				header.getInt(SnapshotFormat.TIP_HEIGHT_OFFSET)) + 1;

			return new Layout(header, fields, addressCount,
				region(channel, "address table", header.getLong(SnapshotFormat.ADDRESS_TABLE_OFFSET),
					addressCount, SnapshotFormat.ADDRESS_RECORD_SIZE),
				region(channel, "block time table", header.getLong(SnapshotFormat.BLOCK_TIME_TABLE_OFFSET),
					blockTimeCount, SnapshotFormat.BLOCK_TIME_RECORD_SIZE),
				region(channel, "entry table", header.getLong(SnapshotFormat.ENTRY_TABLE_OFFSET), entryCount,
					SnapshotFormat.ENTRY_RECORD_SIZE),
				region(channel, "transaction table", header.getLong(SnapshotFormat.TRANSACTION_TABLE_OFFSET),
					transactionCount, Hashing.HASH_SIZE));
		}
	}

	private record Region(String table, long offset, long size) {
		ByteBuffer read(FileChannel channel) throws IOException {
			final ByteBuffer buffer = ByteBuffer.allocate((int) size);

			while (buffer.hasRemaining()) {
				if (channel.read(buffer, offset + buffer.position()) < 0) {
					throw new EOFException("Snapshot " + table + " at " + offset
						+ " runs past the end of the file");
				}
			}

			return buffer.flip();
		}

		ByteBuffer map(FileChannel channel) throws IOException {
			return channel.map(FileChannel.MapMode.READ_ONLY, offset, size);
		}
	}
}
