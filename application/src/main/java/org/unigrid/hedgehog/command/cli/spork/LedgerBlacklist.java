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

import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import org.unigrid.hedgehog.model.spork.GridSpork;
import org.unigrid.hedgehog.model.spork.LedgerBlacklist.SporkData;
import picocli.CommandLine.Command;

@Command(name = "ledger-blacklist", hidden = true,
	description = "The legacy addresses held back from claims; to set them, the data is a file with one per line."
)
public class LedgerBlacklist extends SporkCommand<SporkData> {
	private final FileSystem fileSystem;

	public LedgerBlacklist() {
		this(FileSystems.getDefault());
	}

	LedgerBlacklist(final FileSystem fileSystem) {
		this.fileSystem = fileSystem;
	}

	@Override
	protected GridSpork.Type type() {
		return GridSpork.Type.LEDGER_BLACKLIST;
	}

	/* The list replaces the one before it as a whole */
	@Override
	protected void apply(final SporkData data, final GridSpork spork) {
		spork.setData(data);
	}

	@Override
	protected SporkData read(final String name) {
		return new AddressFile(spec().commandLine(), fileSystem.getPath(name)).read(hashes -> {
			final SporkData data = new SporkData();

			data.setLegacyAddresses(hashes);
			data.validate();
			return data;
		});
	}
}
