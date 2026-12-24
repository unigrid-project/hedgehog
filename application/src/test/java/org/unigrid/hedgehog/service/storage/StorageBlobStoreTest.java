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

package org.unigrid.hedgehog.service.storage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Assume;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.Tuple;
import net.jqwik.api.Tuple.Tuple2;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.instanceOf;
import static org.unigrid.hedgehog.jqwik.Expect.assertThrows;
import org.unigrid.hedgehog.model.spork.StorageSpork;
import org.unigrid.hedgehog.model.storage.Fingerprint;
import org.unigrid.hedgehog.model.storage.FingerprintKeys;
import org.unigrid.hedgehog.model.storage.GroupKey;
import org.unigrid.hedgehog.model.storage.StorageLayout;
import org.unigrid.hedgehog.model.storage.placement.TopologyGridnodeDirectory;
import org.unigrid.hedgehog.s3.spi.Blob;
import org.unigrid.hedgehog.s3.spi.BlobId;
import org.unigrid.hedgehog.s3.spi.BlobNotFoundException;
import org.unigrid.hedgehog.s3.spi.BlobStore;
import org.unigrid.hedgehog.s3.spi.BlobStoreException;
import org.unigrid.hedgehog.s3.spi.BlobUnavailableException;

public class StorageBlobStoreTest {
	@Provide
	Arbitrary<Tuple2<StorageSpork.SporkData, byte[]>> scenarios() {
		return StorageArbitraries.parameters().flatMap(parameters -> StorageArbitraries.files(parameters)
			.map(file -> Tuple.of(parameters, file)));
	}

	@Provide
	Arbitrary<StorageSpork.SporkData> parameters() {
		return StorageArbitraries.parameters();
	}

	private static StorageFleet fleet(final StorageSpork.SporkData parameters) {
		return new StorageFleet(parameters, parameters.window());
	}

	private static BlobStore store(final StorageFleet fleet, final long seed) {
		return new StorageBlobStore(fleet.service(new SeededSecureRandom(seed)));
	}

	private static BlobId store(final BlobStore store, final byte[] file) throws Exception {
		return store.store(new ByteArrayInputStream(file));
	}

	private static byte[] read(final Blob blob) throws Exception {
		final ByteArrayOutputStream output = new ByteArrayOutputStream();

		blob.writeTo(output);
		return output.toByteArray();
	}

	@Property(tries = 30)
	public void readsBackWhatItStored(@ForAll("scenarios") final Tuple2<StorageSpork.SporkData, byte[]> scenario,
		@ForAll final long seed) throws Exception {

		final BlobStore store = store(fleet(scenario.get1()), seed);
		final Blob blob = store.open(store(store, scenario.get2()));

		assertThat(blob.size(), equalTo((long) scenario.get2().length));
		assertThat(read(blob), equalTo(scenario.get2()));
	}

	/* The parts outside the range are lost here, so a read that asks the gridnodes for any of them fails. The first part
	   is read as the blob is opened, to tell a caller early that a blob is lost. */
	@Property(tries = 60)
	public void readsARangeWithoutTheRestOfTheBlob(
		@ForAll("scenarios") final Tuple2<StorageSpork.SporkData, byte[]> scenario, @ForAll final long seed)
		throws Exception {

		final byte[] file = scenario.get2();
		final Random random = new Random(seed);
		final int offset = random.nextInt(file.length + 1);
		final int length = random.nextInt(Math.min(file.length - offset, file.length / 4) + 1);
		final StorageFleet fleet = fleet(scenario.get1());
		final BlobStore store = store(fleet, seed);
		final BlobId id = store(store, file);
		final FingerprintKeys keys = new FingerprintKeys(Fingerprint.parse(id.value()));
		final StorageLayout layout = StorageLayout.of(scenario.get1().layout(), file.length);
		final long stripeBytes = (long) scenario.get1().layout().payloadSize() * layout.dataChunksIn(0);

		for (int stripe = 1; stripe < layout.stripes(); stripe++) {
			if (length == 0 || (stripe + 1) * stripeBytes <= offset || stripe * stripeBytes >= offset + length) {
				for (int index = 0; index < layout.dataChunksIn(stripe) + layout.parityChunksIn(stripe); index++) {
					fleet.forget(new GroupKey(keys.chunkSeed(stripe, index)).groupId());
				}
			}
		}

		final ByteArrayOutputStream output = new ByteArrayOutputStream();

		store.open(id).writeTo(output, offset, length);
		assertThat(output.toByteArray(), equalTo(Arrays.copyOfRange(file, offset, offset + length)));
	}

	/* An empty range needs no part of the blob, wherever it begins. The first stripe is read as the blob is opened. */
	@Property(tries = 20)
	public void readsAnEmptyRangeThoughTheRestOfTheBlobIsLost(
		@ForAll("scenarios") final Tuple2<StorageSpork.SporkData, byte[]> scenario, @ForAll final long seed)
		throws Exception {

		final byte[] file = scenario.get2();
		final StorageFleet fleet = fleet(scenario.get1());
		final BlobStore store = store(fleet, seed);
		final BlobId id = store(store, file);
		final FingerprintKeys keys = new FingerprintKeys(Fingerprint.parse(id.value()));
		final StorageLayout layout = StorageLayout.of(scenario.get1().layout(), file.length);

		for (int stripe = 1; stripe < layout.stripes(); stripe++) {
			for (int index = 0; index < layout.dataChunksIn(stripe) + layout.parityChunksIn(stripe); index++) {
				fleet.forget(new GroupKey(keys.chunkSeed(stripe, index)).groupId());
			}
		}

		final Blob blob = store.open(id);
		final ByteArrayOutputStream output = new ByteArrayOutputStream();

		for (int offset = 0; offset <= file.length; offset++) {
			blob.writeTo(output, offset, 0);
		}

		assertThat(output.size(), equalTo(0));
	}

	@Property(tries = 10)
	public void refusesARangeOutsideTheBlob(@ForAll("scenarios") final Tuple2<StorageSpork.SporkData, byte[]> scenario,
		@ForAll final long seed) throws Exception {

		final BlobStore store = store(fleet(scenario.get1()), seed);
		final Blob blob = store.open(store(store, scenario.get2()));

		assertThrows(IndexOutOfBoundsException.class, () -> blob.writeTo(new ByteArrayOutputStream(),
			scenario.get2().length, 1));
	}

	@Property(tries = 20)
	public void forgetsADeletedBlob(@ForAll("scenarios") final Tuple2<StorageSpork.SporkData, byte[]> scenario,
		@ForAll final long seed) throws Exception {

		final BlobStore store = store(fleet(scenario.get1()), seed);
		final BlobId id = store(store, scenario.get2());

		store.delete(id);
		assertThrows(BlobNotFoundException.class, () -> store.open(id));
		assertThrows(BlobNotFoundException.class, () -> store.delete(id));
	}

	@Property(tries = 20)
	public void findsNothingBehindIdsItNeverHandedOut(@ForAll("parameters") final StorageSpork.SporkData parameters,
		@ForAll final long seed) {

		final BlobStore store = store(fleet(parameters), seed);

		assertThrows(BlobNotFoundException.class, () -> store.open(new BlobId("not a fingerprint")));
		assertThrows(BlobNotFoundException.class, () -> store.open(new BlobId(Fingerprint
			.generate(new SeededSecureRandom(seed)).encode())));
	}

	@Property(tries = 20)
	public void reportsTooFewGridnodesOrNoSporkAsUnavailable(@ForAll("parameters") final StorageSpork.SporkData parameters,
		@ForAll final long seed) {

		final StorageFleet small = new StorageFleet(parameters, parameters.layout().guaranteedFragments() - 1);
		final BlobStore disabled = new StorageBlobStore(new StorageService(small.directory("client"),
			small.getTransport(), Optional::empty, new SeededSecureRandom(seed), Duration.ZERO));

		assertThrows(BlobUnavailableException.class, () -> store(store(small, seed), new byte[1]));
		assertThrows(BlobUnavailableException.class, () -> store(disabled, new byte[1]));
		assertThrows(BlobUnavailableException.class, () -> disabled.open(new BlobId(Fingerprint
			.generate(new SeededSecureRandom(seed)).encode())));
	}

	/* "Not found" would let whoever deletes the blob forget it while the network still holds it */
	@Property(tries = 20)
	public void doesNotCallABlobGoneWhileTooFewGridnodesCanBeReached(
		@ForAll("scenarios") final Tuple2<StorageSpork.SporkData, byte[]> scenario, @ForAll final long seed)
		throws Exception {

		final StorageFleet fleet = fleet(scenario.get1());
		final BlobStore store = store(fleet, seed);
		final BlobId id = store(store, scenario.get2());
		final BlobStore newcomer = new StorageBlobStore(new StorageService(
			new TopologyGridnodeDirectory(List::of, () -> "client"), fleet.getTransport(), fleet::spork,
			new SeededSecureRandom(seed), Duration.ZERO));

		assertThrows(BlobUnavailableException.class, () -> newcomer.open(id));
		assertThrows(BlobUnavailableException.class, () -> newcomer.delete(id));

		fleet.getGridnodes().forEach(gridnode -> fleet.getTransport().offline(gridnode.getId()));
		assertThrows(BlobUnavailableException.class, () -> store.open(id));
		assertThrows(BlobUnavailableException.class, () -> store.delete(id));

		fleet.getGridnodes().forEach(gridnode -> fleet.getTransport().online(gridnode.getId()));
		store.delete(id);
		assertThrows(BlobNotFoundException.class, () -> store.open(id));
	}

	@Property(tries = 20)
	public void reportsLostDataAsAFailureOfTheStore(@ForAll("scenarios") final Tuple2<StorageSpork.SporkData, byte[]> scenario,
		@ForAll final long seed) throws Exception {

		final StorageFleet fleet = fleet(scenario.get1());
		final BlobStore store = store(fleet, seed);
		final BlobId id = store(store, scenario.get2());
		final FingerprintKeys keys = new FingerprintKeys(Fingerprint.parse(id.value()));
		final StorageLayout layout = StorageLayout.of(scenario.get1().layout(), scenario.get2().length);

		Assume.that(layout.stripes() > 0);

		final int lost = new Random(seed).nextInt(layout.stripes());

		for (int index = 0; index < layout.dataChunksIn(lost) + layout.parityChunksIn(lost); index++) {
			fleet.forget(new GroupKey(keys.chunkSeed(lost, index)).groupId());
		}

		final BlobStoreException failure = assertThrows(BlobStoreException.class, () -> read(store.open(id)));

		assertThat(failure.getClass(), equalTo(BlobStoreException.class));
		assertThat(failure.getCause(), instanceOf(DataLossException.class));
	}
}
