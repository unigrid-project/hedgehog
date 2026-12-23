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

package org.unigrid.hedgehog.jqwik;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import lombok.Getter;
import lombok.SneakyThrows;
import mockit.Invocation;
import mockit.Mock;
import mockit.MockUp;

/* A file takes as much of what it is given as fits and tells how much that was, which on a disk that fills up is less
   than all of it. The files of an in-memory file system take everything, so here each write to one takes as many bytes
   as it is let to, and one that may take none fails. Install it once in a container, as one on top of another would
   call itself. */
public final class ShortWritesMockUp extends MockUp<FileChannel> implements AutoCloseable {
	private volatile int mostBytes = Integer.MAX_VALUE;
	@Getter private volatile FileChannel lastWritten;

	public ShortWritesMockUp() {
		super(inMemory());
	}

	@SneakyThrows
	private static Class<?> inMemory() {
		return Class.forName("com.google.common.jimfs.JimfsFileChannel");
	}

	public ShortWritesMockUp taking(int bytes) {
		mostBytes = bytes;
		return this;
	}

	/* A mock may outlive the test that installed it, so writes take everything again */
	@Override
	public void close() {
		taking(Integer.MAX_VALUE);
	}

	@Mock
	public int write(Invocation invocation, ByteBuffer source) throws IOException {
		final int limit = source.limit();

		lastWritten = invocation.getInvokedInstance();

		if (mostBytes == 0) {
			throw new IOException("No space left on device");
		}

		source.limit(source.position() + Math.min(source.remaining(), mostBytes));

		try {
			return invocation.<Integer>proceed(source);
		} finally {
			source.limit(limit);
		}
	}
}
