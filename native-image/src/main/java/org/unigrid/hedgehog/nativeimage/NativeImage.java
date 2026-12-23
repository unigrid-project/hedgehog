/*
    Unigrid Hedgehog
    Copyright © 2021-2026 Stiftelsen The Unigrid Foundation

    This program is free software: you can redistribute it and/or modify it under the terms of the
    addended GNU Affero General Public License as published by the The Unigrid Foundation and
    the Free Software Foundation, version 3 of the License (see COPYING and COPYING.addendum).

    This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
    even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
    GNU Affero General Public License and the addendum for more details.

    You should have received an addended copy of the GNU Affero General Public License with this program.
    If not, see <http://www.gnu.org/licenses/> and <https://github.com/unigrid-project/hedgehog>.
 */

package org.unigrid.hedgehog.nativeimage;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.compress.utils.IOUtils;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.apache.commons.lang3.ArrayUtils;
import org.unigrid.hedgehog.common.model.ApplicationDirectory;

public class NativeImage {
	private static final String FORCE_UNPACK = "--force-unpack";
	private static final String LAUNCHER_DEBUG = "--launcher-debug";
	private static final String MAIN_CLASS = "org.unigrid.hedgehog.Hedgehog";

	/* Goes to stderr, as the output of the node is not touched by it */
	private static void debug(boolean enabled, String format, Object... values) {
		if (enabled) {
			System.err.println("[launcher] " + String.format(format, values));
		}
	}

	/* The node keeps the working directory and the streams of the launcher, so that relative paths in the arguments
	   mean what they say, a prompt can be answered and output can be redirected. No script is in between that would
	   split the arguments. The class path is a wildcard, as a command line on Windows is too short to list the jars. */
	private static int start(Path image, String[] args, boolean debug) throws InterruptedException, IOException {
		final String java = image.resolve(NativeProperties.BIN_DIRECTORY)
			.resolve(NativeProperties.getJavaExecutable()).toString();

		final String classPath = image.resolve("conf") + File.pathSeparator + image.resolve("cp") + File.separator + "*";
		final String[] command = ArrayUtils.addAll(new String[] { java, "-cp", classPath, MAIN_CLASS }, args);

		debug(debug, "running %s", String.join(" ", command));

		final int exitValue = new ProcessBuilder(command).inheritIO().start().waitFor();

		debug(debug, "the node exited with %d", exitValue);
		return exitValue;
	}

	public static void main(String[] args) throws InterruptedException, IOException {
		final InputStream archive = Thread.currentThread().getContextClassLoader()
			.getResourceAsStream(NativeProperties.getBundledJlinkZip().toString());

		final boolean debug = ArrayUtils.contains(args, LAUNCHER_DEBUG);
		final ApplicationDirectory applicationDirectory = ApplicationDirectory.create();
		final Path jlinkDistribution = applicationDirectory.getUserDataDir().resolve(
			Path.of(NativeProperties.getHash())
		);

		debug(debug, "runtime %s exists=%s", jlinkDistribution, Files.exists(jlinkDistribution));

		if (Files.notExists(jlinkDistribution) || ArrayUtils.contains(args, FORCE_UNPACK)) {
			debug(debug, "unpacking into %s", applicationDirectory.getUserDataDir());
			final SeekableByteChannel channel = new SeekableInMemoryByteChannel(IOUtils.toByteArray(archive));
			Unzipper.unzip(channel, applicationDirectory.getUserDataDir());
		}

		System.exit(start(jlinkDistribution,
			ArrayUtils.removeAllOccurrences(ArrayUtils.removeAllOccurrences(args, FORCE_UNPACK), LAUNCHER_DEBUG),
			debug));
	}
}
