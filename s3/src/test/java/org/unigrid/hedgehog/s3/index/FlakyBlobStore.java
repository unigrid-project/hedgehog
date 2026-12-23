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

package org.unigrid.hedgehog.s3.index;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.Setter;
import org.unigrid.hedgehog.s3.spi.Blob;
import org.unigrid.hedgehog.s3.spi.BlobId;
import org.unigrid.hedgehog.s3.spi.BlobNotFoundException;
import org.unigrid.hedgehog.s3.spi.BlobStore;
import org.unigrid.hedgehog.s3.spi.BlobUnavailableException;
import org.unigrid.hedgehog.s3.spi.MemoryBlobStore;

/* A memory store that can be told to fail a coming store call or every delete, the way a store with too few nodes online does, and
   that remembers which blobs it holds and which ids it was asked to delete */
public class FlakyBlobStore implements BlobStore {
	private final MemoryBlobStore blobs = new MemoryBlobStore();
	private final AtomicInteger storesUntilFailure = new AtomicInteger(-1);
	@Setter private volatile boolean refusingDeletes;
	private final Set<BlobId> stored = ConcurrentHashMap.newKeySet();
	private final Set<BlobId> deletions = ConcurrentHashMap.newKeySet();

	public void failStoreAfter(final int successes) {
		storesUntilFailure.set(successes);
	}

	public void heal() {
		storesUntilFailure.set(-1);
	}

	public Set<BlobId> stored() {
		return Set.copyOf(stored);
	}

	public Set<BlobId> deletions() {
		return Set.copyOf(deletions);
	}

	@Override
	public BlobId store(final InputStream input) throws IOException, BlobUnavailableException {
		if (storesUntilFailure.getAndUpdate(count -> count >= 0 ? count - 1 : count) == 0) {
			throw new BlobUnavailableException("Too few storage nodes online");
		}

		final BlobId id = blobs.store(input);

		stored.add(id);
		return id;
	}

	@Override
	public Blob open(final BlobId id) throws BlobNotFoundException {
		return blobs.open(id);
	}

	@Override
	public void delete(final BlobId id) throws BlobNotFoundException, BlobUnavailableException {
		if (refusingDeletes) {
			throw new BlobUnavailableException("Too few storage nodes online");
		}

		deletions.add(id);
		blobs.delete(id);
		stored.remove(id);
	}
}
