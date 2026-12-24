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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import lombok.SneakyThrows;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.PropagationMode;
import org.bitcoinj.base.Base58;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.equalTo;
import org.unigrid.hedgehog.Hedgehog;
import org.unigrid.hedgehog.command.HedgehogCli;
import org.unigrid.hedgehog.command.cli.SporkCommands;
import static org.unigrid.hedgehog.command.cli.SporkCommands.PROPOSER;
import static org.unigrid.hedgehog.command.cli.SporkCommands.proposed;
import static org.unigrid.hedgehog.command.cli.SporkCommands.subcommand;
import org.unigrid.hedgehog.command.util.FakeSporkNode;
import org.unigrid.hedgehog.command.util.RestCommandFixture;
import org.unigrid.hedgehog.command.util.RestCommandFixture.Result;
import static org.unigrid.hedgehog.jqwik.Expect.assertThrows;
import static org.unigrid.hedgehog.model.bootstrap.AddressSnapshots.addressOf;
import org.unigrid.hedgehog.jqwik.MockitHook;
import org.unigrid.hedgehog.model.bootstrap.AddressSnapshots;
import org.unigrid.hedgehog.model.spork.GridSpork.Type;
import org.unigrid.hedgehog.model.spork.LedgerBlacklistTest;
import static org.unigrid.hedgehog.service.ledger.LedgerKeyFixtures.plainFileSystem;
import static org.unigrid.hedgehog.service.ledger.LedgerKeyFixtures.write;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;

@AddLifecycleHook(value = MockitHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class LedgerBlacklistCommandTest implements SporkCommands.FakedBoard, SporkCommands.Reports {
	private static final String NAME = "ledger-blacklist";
	private static final String LOCATION = "/gridspork/ledger-blacklist";
	private static final String FILE = "/lists/blacklist.txt";
	private static final int CAP = 4096;

	@Provide
	public Arbitrary<List<String>> lists() {
		return LedgerBlacklistTest.hashes().list().uniqueElements().ofMaxSize(30);
	}

	@Provide
	public Arbitrary<String> notAddresses() {
		return Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(30);
	}

	private static CommandLine.IFactory readingFrom(FileSystem fs) {
		return new CommandLine.IFactory() {
			@Override
			public <K> K create(Class<K> type) throws Exception {
				return type == LedgerBlacklist.class ? type.cast(new LedgerBlacklist(fs))
					: CommandLine.defaultFactory().create(type);
			}
		};
	}

	/* A node that holds no blacklist yet takes the first version of it */
	private static Runnable set(FileSystem fs, String key) {
		return (Runnable) new CommandLine(new GridSporkSet(), readingFrom(fs)).parseArgs("-D", FILE, "-k", key, NAME,
			"--first-version").subcommand().commandSpec().userObject();
	}

	private static HedgehogCli.Result setThroughTheTree(FileSystem fs) {
		return HedgehogCli.run(() -> new CommandLine(Hedgehog.class, readingFrom(fs)),
			"cli", "gridspork-set", "-D", FILE, "-k", "0".repeat(64), NAME);
	}

	/* Everything a hand-kept list holds that is no address: blank lines, remarks, padding and a remark per line */
	private static String decorated(List<String> hashes) {
		final List<String> lines = new ArrayList<>(List.of("# Held back from claims", "", "   "));

		hashes.forEach(hash -> lines.addAll(List.of("  " + addressOf(hash) + "  # listed by the board", "",
			"# --")));
		return String.join("\n", lines) + "\n";
	}

	@Property(tries = 10)
	public void getsAndPrintsTheBlacklist(@ForAll("reports") String spork) {
		SporkCommands.assertPrints(NAME, LOCATION, spork);
	}

	@SneakyThrows
	@Property(tries = 15)
	public void proposesTheHashesOfTheListedAddressesSignedHereWithTheKey(@ForAll("lists") List<String> hashes) {
		try (FileSystem fs = plainFileSystem()) {
			final FakeSporkNode node = new FakeSporkNode();

			write(fs, FILE, decorated(hashes), null);

			assertThat(proposed(RestCommandFixture.run(set(fs, PROPOSER.getPrivateKey()), node), node,
				Type.LEDGER_BLACKLIST).getData(), equalTo(LedgerBlacklistTest.with(Set.copyOf(hashes))));
		}
	}

	@SneakyThrows
	@Property(tries = 20)
	public void namesTheLineOfTheAddressThatIsNone(@ForAll("lists") List<String> hashes,
		@ForAll("notAddresses") String bad, @ForAll @IntRange(min = 0, max = 30) int where) {

		try (FileSystem fs = plainFileSystem()) {
			final List<String> lines = new ArrayList<>(hashes.stream()
				.map(AddressSnapshots::addressOf).toList());
			final int line = Math.min(where, lines.size());

			lines.add(line, bad);
			write(fs, FILE, String.join("\n", lines), null);

			final HedgehogCli.Result result = setThroughTheTree(fs);

			assertThat(result.exitCode(), equalTo(2));
			assertThat(result.err(), containsString("Line " + (line + 1) + " of " + FILE + " is not a legacy address"));
			assertThat(result.out(), emptyString());
			result.assertNoStackTrace();
		}
	}

	@SneakyThrows
	@Example
	public void refusesAnAddressOfAnotherNetwork() {
		final String foreign = Base58.encodeChecked(0, new byte[20]);

		try (FileSystem fs = plainFileSystem()) {
			write(fs, FILE, "# list\n\n" + foreign + "\n", null);

			final HedgehogCli.Result result = setThroughTheTree(fs);

			assertThat(result.exitCode(), equalTo(2));
			assertThat(result.err(), containsString("Line 3 of " + FILE));
			assertThat(result.err(), containsString("not for this network"));
		}
	}

	@SneakyThrows
	@Example
	public void refusesAListLongerThanTheSporkHolds() {
		final List<String> lines = IntStream.rangeClosed(0, CAP)
			.mapToObj(index -> addressOf("%040x".formatted(index)))
			.toList();

		try (FileSystem fs = plainFileSystem()) {
			write(fs, FILE, String.join("\n", lines), null);

			final HedgehogCli.Result result = setThroughTheTree(fs);

			assertThat(result.exitCode(), equalTo(2));
			assertThat(result.err(), containsString("at most " + CAP));
			result.assertNoStackTrace();
		}
	}

	@SneakyThrows
	@Example
	public void namesAFileItCannotRead() {
		try (FileSystem fs = plainFileSystem()) {
			final HedgehogCli.Result result = setThroughTheTree(fs);

			assertThat(result.exitCode(), equalTo(2));
			assertThat(result.err(), containsString("Cannot read the legacy addresses from " + FILE));
			assertThat(result.out(), emptyString());
			result.assertNoStackTrace();
		}
	}

	@Example
	public void refusesToRunUnderAnUnknownCommand() {
		final CommandSpec unknown = CommandSpec.create().addSubcommand(NAME, new CommandLine(new LedgerBlacklist()));

		assertThrows(UnsupportedOperationException.class, () -> subcommand(unknown, NAME).run());
	}
}
