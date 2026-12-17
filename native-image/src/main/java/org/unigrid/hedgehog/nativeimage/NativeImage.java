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

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.compress.utils.IOUtils;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.apache.commons.exec.CommandLine;
import org.apache.commons.exec.DefaultExecutor;
import org.apache.commons.exec.ExecuteException;
import org.apache.commons.lang3.ArrayUtils;
import org.unigrid.hedgehog.common.model.ApplicationDirectory;

public class NativeImage {
	private static final String FORCE_UNPACK = "--force-unpack";
	private static final String LAUNCHER_DEBUG = "--launcher-debug";

	/* Goes to stderr, as the output of the node is not touched by it */
	private static void debug(boolean enabled, String format, Object... values) {
		if (enabled) {
			System.err.println("[launcher] " + String.format(format, values));
		}
	}

	private static int start(Path basePath, String[] args, boolean debug)
		throws ExecuteException, InterruptedException, IOException {
		final Path script = basePath.resolve(Path.of(
			NativeProperties.BIN_DIRECTORY, NativeProperties.getRunScript())
		);

		debug(debug, "script %s exists=%s", script, Files.exists(script));

		final CommandLine cmdLine = new CommandLine(script.toString());
		cmdLine.addArguments(args);
		debug(debug, "running %s", cmdLine);

		final DefaultExecutor executor = DefaultExecutor.builder().get();
		executor.setExitValue(0);

		try {
			final int exitValue = executor.execute(cmdLine);

			debug(debug, "the script exited with %d", exitValue);
			return exitValue;

		/* error code 1/2 comes from PicoCLI, which has already printed it: it is handed on as the exit code,
		   without a stack trace */
		} catch (ExecuteException ex) {
			debug(debug, "the script exited with %d: %s", ex.getExitValue(), ex.getMessage());

			if (ex.getExitValue() != 1 && ex.getExitValue() != 2) {
				throw ex;
			}

			return ex.getExitValue();
		}
	}

	public static void main(String[] args) throws ExecuteException, InterruptedException, IOException {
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
