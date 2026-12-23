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

package org.unigrid.hedgehog.command.cli.spork;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.unigrid.hedgehog.model.bootstrap.LegacyAddressHex;
import picocli.CommandLine;
import picocli.CommandLine.ParameterException;

/* A file of legacy addresses, one to a line, with blank lines and what follows a # left out. A mistake in it is told
   with the usage of the command, by the line it is on. The addresses are decoded here, as a node only ever sees and
   checks their hashes. */
@RequiredArgsConstructor
final class AddressFile {
	private static final String COMMENT = "#";

	private final CommandLine commandLine;
	private final Path file;

	/* The data that is made of the hashes, which refuses them with an IllegalArgumentException as a node would */
	<D> D read(Function<Set<String>, D> data) {
		final List<String> lines = lines();
		final Set<String> hashes = new TreeSet<>();

		for (int index = 0; index < lines.size(); index++) {
			final String address = StringUtils.substringBefore(lines.get(index), COMMENT).strip();

			if (!address.isEmpty()) {
				hashes.add(hashOf(address, index + 1));
			}
		}

		try {
			return data.apply(hashes);
		} catch (IllegalArgumentException ex) {
			throw mistake("The addresses in " + file + " are not accepted: " + ex.getMessage(), ex);
		}
	}

	private List<String> lines() {
		try {
			return Files.readAllLines(file);
		} catch (IOException ex) {
			throw mistake("Cannot read the legacy addresses from " + file + ": " + ex, ex);
		}
	}

	private String hashOf(String address, int line) {
		try {
			return LegacyAddressHex.hashOf(address);
		} catch (IllegalArgumentException ex) {
			throw mistake("Line %d of %s is not a legacy address: %s".formatted(line, file,
				ex.getMessage()), ex);
		}
	}

	private ParameterException mistake(String message, Exception cause) {
		return new ParameterException(commandLine, message, cause);
	}
}
