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

package org.unigrid.hedgehog.service.ledger;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.SneakyThrows;
import net.jqwik.api.Example;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.PropagationMode;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.comparesEqualTo;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import org.unigrid.hedgehog.Hedgehog;
import org.unigrid.hedgehog.client.rest.RestClient;
import org.unigrid.hedgehog.command.HedgehogCli;
import org.unigrid.hedgehog.command.RestCli;
import org.unigrid.hedgehog.jqwik.RestoreOptionsHook;
import org.unigrid.hedgehog.ledger.AccountKey;
import org.unigrid.hedgehog.model.spork.GridSpork.Type;
import org.unigrid.hedgehog.model.spork.MintStorage;
import org.unigrid.hedgehog.model.spork.MintStorage.SporkData.Location;
import org.unigrid.hedgehog.server.rest.RestServer;
import picocli.CommandLine;

/* A mint as the board makes it, on a running network: the first member proposes it with the command line at one
   node, the second member co-signs it with the command line at another node, which got the proposal from its peer,
   and every node then holds the spork and answers the balances it grants, those of the snapshot over REST and those
   of the ledger. Each member signs with a board key of their own. */
@AddLifecycleHook(value = RestoreOptionsHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class LedgerBoardMintAcceptanceTest extends BaseLedgerAcceptanceTest {
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final Pattern DIGEST = Pattern.compile("\"digest\"\\s*:\\s*\"([0-9a-f]{128})\"");
	private static final int PROPOSING = 0;
	private static final int COSIGNING = 1;
	private static final long DAY = 86_400;

	/* The address of the example of EIP-55, in the mixed case that holds its checksum */
	private static final String EVM = "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed";

	@Override
	protected void ready() {
		awaitSigning();

		if (Objects.isNull(fleet().sporkOn(0, Type.MINT_STORAGE))) {
			publishMints(Map.of());
		}

		super.ready();
	}

	private HedgehogCli.Result cli(final int node, final String... command) {
		return RestCli.run(() -> new CommandLine(Hedgehog.class), fleet().restOf(node), command);
	}

	private static HedgehogCli.Result succeeded(final HedgehogCli.Result result) {
		assertThat(result.out() + result.err(), result.exitCode(), is(0));
		result.assertNoStackTrace();
		return result;
	}

	/* The first member grows the mint spork by one entry, over the proposal that waits if there is one; gives the
	   digest of the proposal as the node now holds it */
	private String grow(final String address, final String number, final String amount, final String... options) {
		final String[] line = Stream.concat(Stream.of("gridspork-grow", "-k", FleetSporks.proposerKey(), "-D", amount,
			"mint-storage", "--address", address, "--time", number), Stream.of(options)).toArray(String[]::new);

		final Matcher digest = DIGEST.matcher(succeeded(cli(PROPOSING, line)).out());

		assertThat("a digest in the answer", digest.find(), is(true));
		return digest.group(1);
	}

	private MintStorage.SporkData mintsOn(final int node) {
		return Optional.ofNullable(fleet().sporkOn(node, Type.MINT_STORAGE)).map(spork ->
			spork.<MintStorage.SporkData>getData()).orElseGet(MintStorage.SporkData::new);
	}

	@SneakyThrows
	private BigDecimal snapshotBalanceOn(final int node, final String address) {
		final RestServer server = fleet().restOf(node);

		try (RestClient client = new RestClient(server.getHostName(), server.getPort(), true, server.getToken())) {
			final String answer = client.get("/bootstrap/address/" + address).readEntity(String.class);

			return new BigDecimal(JSON.readTree(answer).get("balance").asText());
		}
	}

	@Example
	public void shouldMintOnEveryNodeWhatOneMemberProposedAtOneNodeAndTheOtherCosignedAtAnother() {
		final AccountKey account = account();
		final LegacyWallet wallet = outsider();
		final long evmTime = Instant.now().getEpochSecond() + DAY;
		final long accountTime = secondsAgo(60);
		final int height = fleet().tipHeight() + 1;

		ready();

		final long supply = fleet().supplyOn(0);

		grow(account.toString(), String.valueOf(accountTime), "2.5", "--allow-past");
		grow(wallet.base58(), String.valueOf(height), "1.5");

		final String digest = grow(EVM, String.valueOf(evmTime), "4");

		await().atMost(PATIENCE).until(() -> cli(COSIGNING, "gridspork-pending").out().contains(digest));
		assertThat(mintsOn(COSIGNING).getMints().size(), is(0));

		final HedgehogCli.Result cosigned = succeeded(cli(COSIGNING, "gridspork-cosign", "-k",
			FleetSporks.cosignerKey(), digest));

		assertThat(cosigned.out(), containsString("Co-signed " + digest));

		final Set<Location> entries = Set.of(entry(account, accountTime), entry(wallet, height),
			entry(EVM.toLowerCase(), evmTime));

		await().atMost(PATIENCE).until(() -> everywhere(node -> mintsOn(node).getMints().keySet()
			.equals(entries)));

		for (int node : new int[] { PROPOSING, COSIGNING }) {
			final String shown = succeeded(cli(node, "gridspork-get", "mint-storage")).out();

			assertThat(shown, containsString(account.toString()));
			assertThat(shown, containsString(wallet.base58()));
			assertThat(shown, containsString(EVM.toLowerCase()));
		}

		awaitBalance(account, 250_000_000L);
		awaitBalance(wallet.address(), 150_000_000L);
		/* The ledger holds no EVM address, so only the account and the wallet add to its supply */
		awaitSupply(supply + 250_000_000L + 150_000_000L);

		IntStream.range(0, fleet().size()).filter(fleet()::isRunning).forEach(node -> {
			assertThat("node " + node, snapshotBalanceOn(node, EVM), comparesEqualTo(new BigDecimal("4")));
			assertThat("node " + node, snapshotBalanceOn(node, wallet.base58()),
				comparesEqualTo(new BigDecimal("1.5")));
		});

		assertThat(balances(account), everyItem(is(250_000_000L)));
	}
}
