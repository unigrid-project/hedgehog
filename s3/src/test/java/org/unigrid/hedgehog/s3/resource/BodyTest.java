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

package org.unigrid.hedgehog.s3.resource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import net.jqwik.api.Example;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import org.unigrid.hedgehog.s3.error.S3ErrorCode;
import org.unigrid.hedgehog.s3.error.S3Exception;
import org.unigrid.hedgehog.s3.index.BlobRef;
import static org.unigrid.hedgehog.s3.jqwik.Expect.assertThrows;
import org.unigrid.hedgehog.s3.spi.BlobUnavailableException;
import org.unigrid.hedgehog.s3.spi.MemoryBlobStore;

public class BodyTest {
	private final MemoryBlobStore blobs = new MemoryBlobStore();

	private Body stored() throws IOException {
		return new Body(List.of(new BlobRef(blobs.store(new ByteArrayInputStream(new byte[1])), 0, 1)), "etag", Map.of());
	}

	@Example
	public void keepsTheBodyThatTheIndexRefersTo() throws Exception {
		assertThat(stored().commit(blobs, () -> "stored"), equalTo("stored"));
		assertThat(blobs.size(), equalTo(1));
	}

	@Example
	public void deletesTheBodyOfARefusedWrite() throws Exception {
		final Body body = stored();

		assertThrows(S3Exception.class, () -> body.commit(blobs, () -> {
			throw new S3Exception(S3ErrorCode.PreconditionFailed);
		}));

		assertThat(blobs.size(), equalTo(0));
	}

	/* The index reads its pages from the blob store before it writes to its journal, so nothing refers to the body when
	   one of them cannot be read */
	@Example
	public void deletesTheBodyWhenAPageOfTheIndexCannotBeRead() throws Exception {
		final Body body = stored();

		assertThrows(BlobUnavailableException.class, () -> body.commit(blobs, () -> {
			throw new BlobUnavailableException("Too few gridnodes", null);
		}));

		assertThat(blobs.size(), equalTo(0));
	}

	/* The journal may hold the write by the time that it fails, and a body that the index refers to must stay */
	@Example
	public void keepsTheBodyWhenTheJournalFails() throws Exception {
		final Body body = stored();

		assertThrows(IOException.class, () -> body.commit(blobs, () -> {
			throw new IOException("No space left on device");
		}));

		assertThat(blobs.size(), equalTo(1));
	}
}
