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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/* The content is written beside the file and moved over it in one atomic step, so that a reader, a crash or a full disk
   finds the old content or the new one, never a part of it. Each write makes a file of its own, so that two processes
   never write into each other's. */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AtomicFile {
	/* What Files.createTempFile makes of the name of the file as prefix: the name, a dot, a number and this */
	private static final String TEMPORARY_SUFFIX = ".tmp";

	/* On the disk when this returns. The attributes are those of the new file, from before anything is in it. */
	public static void replace(Path path, byte[] content, FileAttribute<?>... attributes) throws IOException {
		replace(path, content, true, attributes);
	}

	/* As replace(), but it is up to the system when the content reaches the disk, which can take seconds on a busy one:
	   for what is made anew at every start and is of no use after a crash */
	public static void replaceUnforced(Path path, byte[] content, FileAttribute<?>... attributes) throws IOException {
		replace(path, content, false, attributes);
	}

	/* A file that cannot be written or moved is removed, as it may hold secrets and no one looks for it */
	private static void replace(Path path, byte[] content, boolean forced, FileAttribute<?>... attributes)
		throws IOException {

		final Path file = path.toAbsolutePath();
		final Path temporary = Files.createTempFile(file.getParent(), file.getFileName() + ".", TEMPORARY_SUFFIX,
			attributes);

		try {
			write(temporary, content, forced);
			Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);

			if (forced) {
				forceDirectory(file);
			}
		} catch (IOException | RuntimeException ex) {
			removeTemporary(temporary, ex);
			throw ex;
		}
	}

	/* A channel may take a part of what it is given and tells how much only by what remains */
	private static void write(Path temporary, byte[] content, boolean forced) throws IOException {
		final ByteBuffer remaining = ByteBuffer.wrap(content);

		try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
			while (remaining.hasRemaining()) {
				channel.write(remaining);
			}

			if (forced) {
				channel.force(true);
			}
		}
	}

	private static void removeTemporary(Path temporary, Throwable failure) {
		try {
			Files.deleteIfExists(temporary);
		} catch (IOException ex) {
			failure.addSuppressed(ex);
		}
	}

	/* An in-memory file system has no disk to flush to, and Windows does not let a directory be opened */
	private static void forceDirectory(Path file) throws IOException {
		if (file.getFileSystem() != FileSystems.getDefault()
			|| System.getProperty("os.name").startsWith("Windows")) {
			return;
		}

		try (FileChannel directory = FileChannel.open(file.getParent(), StandardOpenOption.READ)) {
			directory.force(true);
		}
	}

	/* A process that dies after replace() made its file and before it moved the file into place leaves the file behind,
	   and no later write names it again. They are removed by whoever alone writes the file then: the regular files that
	   replace() names so, beside the file and in no directory below it. A directory that cannot be listed leaves
	   them, which does no harm. */
	public static void removeAbandoned(Path path) {
		final Path file = path.toAbsolutePath();
		final Pattern abandoned = Pattern.compile(Pattern.quote(file.getFileName() + ".") + "[0-9]+"
			+ Pattern.quote(TEMPORARY_SUFFIX));

		try (Stream<Path> entries = Files.list(file.getParent())) {
			entries.filter(entry -> abandoned.matcher(entry.getFileName().toString()).matches())
				.filter(entry -> Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS))
				.forEach(AtomicFile::removeQuietly);
		} catch (IOException | UncheckedIOException ex) {
			log.atDebug().addArgument(file.getParent()).addArgument(ex.getMessage())
				.log("Could not look for abandoned files of a write in {}: {}");
		}
	}

	private static void removeQuietly(Path abandoned) {
		try {
			Files.deleteIfExists(abandoned);
		} catch (IOException ex) {
			log.atDebug().addArgument(abandoned).addArgument(ex.getMessage())
				.log("Could not remove the abandoned file {} of a write: {}");
		}
	}
}
