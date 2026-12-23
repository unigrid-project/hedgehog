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

package org.unigrid.hedgehog.model.util;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.BeforeContainer;
import net.jqwik.api.lifecycle.PropagationMode;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.unigrid.hedgehog.jqwik.Expect.assertThrows;
import org.unigrid.hedgehog.jqwik.MockitHook;
import org.unigrid.hedgehog.jqwik.ShortWritesMockUp;

@AddLifecycleHook(value = MockitHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class AtomicFileTest {
	private static final byte[] OLD = { 1, 2, 3 };
	private static ShortWritesMockUp writes;

	@BeforeContainer
	private static void before() {
		writes = new ShortWritesMockUp();
	}

	private static Path fileIn(FileSystem files) throws IOException {
		return Files.createDirectories(files.getPath("/data")).resolve("record");
	}

	private static List<Path> beside(Path file) throws IOException {
		try (Stream<Path> entries = Files.list(file.getParent())) {
			return entries.toList();
		}
	}

	@Property(tries = 50)
	public void writesTheWholeContentHoweverLittleTheDiskTakesAtOnce(@ForAll @Size(max = 300) byte[] content,
		@ForAll @IntRange(min = 1, max = 50) int part) throws IOException {

		try (FileSystem files = Jimfs.newFileSystem(Configuration.unix());
			ShortWritesMockUp parts = writes.taking(part)) {

			final Path file = fileIn(files);

			Files.write(file, OLD);
			AtomicFile.replace(file, content);

			assertThat(Files.readAllBytes(file), equalTo(content));
			assertThat(beside(file), contains(file));
		}
	}

	@Example
	public void keepsTheOldContentAndLeavesNoOtherFileWhenTheDiskIsFull() throws IOException {
		final int block = 64;
		final Configuration twoBlocks = Configuration.unix().toBuilder().setBlockSize(block).setMaxSize(2 * block)
			.build();

		try (FileSystem files = Jimfs.newFileSystem(twoBlocks)) {
			final Path file = fileIn(files);

			AtomicFile.replace(file, OLD);
			assertThrows(IOException.class, () -> AtomicFile.replace(file, new byte[2 * block]));

			assertThat(Files.readAllBytes(file), equalTo(OLD));
			assertThat(beside(file), contains(file));
		}
	}

	/* A file system that keeps open files from being replaced or removed would hold one that a failed write leaves open
	   against the next */
	@Example
	public void closesTheFileOfAWriteThatFails() throws IOException {
		try (FileSystem files = Jimfs.newFileSystem(Configuration.unix());
			ShortWritesMockUp none = writes.taking(0)) {

			final Path file = fileIn(files);

			assertThrows(IOException.class, () -> AtomicFile.replace(file, OLD));
			assertThat(none.getLastWritten().isOpen(), is(false));
			assertThat(beside(file).isEmpty(), is(true));
		}
	}
}
