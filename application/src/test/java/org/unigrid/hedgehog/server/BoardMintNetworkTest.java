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

package org.unigrid.hedgehog.server;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import lombok.SneakyThrows;
import mockit.Mock;
import mockit.MockUp;
import net.jqwik.api.Example;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeTry;
import net.jqwik.api.lifecycle.PropagationMode;
import org.apache.commons.lang3.SerializationUtils;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.comparesEqualTo;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import org.jboss.weld.environment.se.WeldContainer;
import org.unigrid.hedgehog.Hedgehog;
import org.unigrid.hedgehog.client.p2p.P2PClient;
import org.unigrid.hedgehog.command.HedgehogCli;
import org.unigrid.hedgehog.command.RestCli;
import org.unigrid.hedgehog.common.model.ApplicationDirectory;
import org.unigrid.hedgehog.jqwik.Instances;
import org.unigrid.hedgehog.jqwik.NamedCDIProvider;
import org.unigrid.hedgehog.jqwik.RestoreOptionsHook;
import org.unigrid.hedgehog.model.Address;
import org.unigrid.hedgehog.model.bootstrap.AddressSnapshots;
import org.unigrid.hedgehog.model.crypto.NetworkKey;
import org.unigrid.hedgehog.model.crypto.Signature;
import org.unigrid.hedgehog.model.network.Node;
import org.unigrid.hedgehog.model.network.Topology;
import org.unigrid.hedgehog.model.option.PreviewOptions;
import org.unigrid.hedgehog.model.option.SnapshotOptions;
import org.unigrid.hedgehog.model.spork.GridSpork;
import org.unigrid.hedgehog.model.spork.GridSpork.Type;
import org.unigrid.hedgehog.model.spork.MintStorage;
import org.unigrid.hedgehog.model.spork.MintStorage.SporkData.Location;
import org.unigrid.hedgehog.model.spork.PendingSporks;
import org.unigrid.hedgehog.model.spork.SporkDatabase;
import org.unigrid.hedgehog.model.spork.SporkLag;
import org.unigrid.hedgehog.model.spork.SporkRelease;
import org.unigrid.hedgehog.server.rest.RestServer;
import org.unigrid.hedgehog.transport.handler.PublishSporkChannelHandler;
import picocli.CommandLine;

/* A mint as the board makes it on a network of nodes as this release runs them, without the ledger and without the
   preview: the first member proposes it with the command line at one node, the second co-signs it with the command
   line at another node that got the proposal from its peers, and the holder of the address then sees the amount in
   the wallet whichever node the wallet runs beside. The wallet reads a legacy address at /bootstrap/address, which
   adds what the mint spork schedules above the tip of the snapshot, and a new (EVM) address from the mint spork. */
@AddLifecycleHook(value = RestoreOptionsHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
@Instances(BoardMintNetworkTest.NODES + 1)
public class BoardMintNetworkTest extends BaseServerTest {
	static final int NODES = 4;
	private static final int PROPOSING = 0;
	private static final int COSIGNING = 2;
	private static final int TIP_HEIGHT = 500;
	private static final long DAY = 86_400;
	private static final Duration PATIENCE = Duration.ofSeconds(60);
	private static final Pattern DIGEST = Pattern.compile("\"digest\"\\s*:\\s*\"([0-9a-f]{128})\"");

	private static final Signature FIRST_MEMBER = newKey();
	private static final Signature SECOND_MEMBER = newKey();

	/* A holder of the snapshot, a legacy address that the snapshot does not hold, and a new address in the mixed
	   case of its checksum (the example of EIP-55) */
	private static final String HOLDER = "11".repeat(20);
	private static final String NEWCOMER = "22".repeat(20);
	private static final String LATECOMER = "33".repeat(20);
	private static final long HOLDING = 12 * 100_000_000L;
	private static final String EVM = "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed";

	private static final List<P2PClient> DIALS = new ArrayList<>();
	private static Path snapshot;

	@SneakyThrows
	private static Signature newKey() {
		return new Signature();
	}

	@Override
	protected boolean isolateContainers() {
		return true;
	}

	@Override
	protected boolean runsRest() {
		return true;
	}

	/* The release leaves the preview off, whatever the base of the server tests turns on */
	@BeforeTry
	void runAsTheRelease() {
		new MockUp<PreviewOptions>() {
			@Mock
			public boolean isPreview() {
				return false;
			}
		};

		new MockUp<NetworkKey>() {
			@Mock
			public String[] getPublicKeys() {
				return new String[] { FIRST_MEMBER.getPublicKey(), SECOND_MEMBER.getPublicKey() };
			}
		};
	}

	@AfterContainer
	@SneakyThrows
	static void takeTheNetworkDown() {
		DIALS.forEach(P2PClient::closeDirty);
		DIALS.clear();

		if (Objects.nonNull(snapshot)) {
			AddressSnapshots.delete(snapshot);
			snapshot = null;
		}
	}

	private static <T> T within(final String container, final Supplier<T> action) {
		final AtomicReference<T> result = new AtomicReference<>();

		NamedCDIProvider.within(container, () -> result.set(action.get()));
		return result.get();
	}

	private static <T> T bean(final String container, final Class<T> type) {
		return WeldContainer.instance(container).select(type).get();
	}

	private RestServer rest(final int node) {
		return servers().get(node).getRest();
	}

	private static String legacy(final String hash) {
		return AddressSnapshots.addressOf(hash);
	}

	/* The snapshot is the one file that every node reads from the data directory, as a node of the release does */
	@SneakyThrows
	private static void installTheSnapshot() {
		final int tipTime = (int) (Instant.now().getEpochSecond() - DAY);
		final Path written = AddressSnapshots.write(Map.of(HOLDER, HOLDING), TIP_HEIGHT, tipTime);

		snapshot = Files.move(written, ApplicationDirectory.create().getUserDataDir()
			.resolve(SnapshotOptions.SNAPSHOT_FILE), StandardCopyOption.REPLACE_EXISTING);
	}

	/* Every node dials every other, so that what one of them takes reaches the rest */
	private void mesh() {
		for (int from = 0; from < NODES; from++) {
			for (int to = 0; to < NODES; to++) {
				if (from != to) {
					dial(from, to);
				}
			}
		}
	}

	private void dial(final int from, final int to) {
		within(containerName(from), () -> {
			final Topology topology = bean(containerName(from), Topology.class);
			final Node node = listenNode(to);
			final P2PClient client = client(to);

			topology.addNode(node);
			topology.modifyNode(node, held -> held.setConnection(Optional.of(client)));
			DIALS.add(client);
			return null;
		});
	}

	@SneakyThrows
	private Node listenNode(final int node) {
		return Node.fromAddress("127.0.0.1:" + servers().get(node).getP2p().getPort());
	}

	@SneakyThrows
	private P2PClient client(final int node) {
		return new P2PClient(servers().get(node).getP2p().getHostName(), servers().get(node).getP2p().getPort());
	}

	private GridSpork stored(final int node, final Type type) {
		return within(containerName(node), () -> bean(containerName(node), SporkDatabase.class).get(type));
	}

	/* The mint spork that the network holds already, as the main network does: signed by both members, with a mint of
	   the old chain at its tip, which the snapshot balance holds already */
	@SneakyThrows
	private void holdTheMintSpork() {
		final MintStorage.SporkData data = new MintStorage.SporkData();
		final GridSpork spork = GridSpork.create(Type.MINT_STORAGE);

		data.setMints(new HashMap<>(Map.of(location(legacy(HOLDER), TIP_HEIGHT), BigDecimal.ONE)));
		spork.archive();
		spork.setData(data);
		spork.sign(FIRST_MEMBER.getPrivateKey());
		spork.cosign(SECOND_MEMBER.getPrivateKey());

		await("every node holds the mint spork").atMost(PATIENCE).until(() -> IntStream.range(0, NODES)
			.filter(node -> Objects.isNull(stored(node, Type.MINT_STORAGE))).peek(node -> deliver(node, spork))
			.count() == 0);
	}

	private void deliver(final int node, final GridSpork spork) {
		final String container = containerName(node);

		within(container, () -> new PublishSporkChannelHandler().receive(SerializationUtils.clone(spork),
			bean(container, SporkDatabase.class), bean(container, PendingSporks.class),
			bean(container, SporkLag.class), "board"));
	}

	private static Location location(final String address, final long number) {
		return new Location(new Address(address), (int) number);
	}

	private HedgehogCli.Result cli(final int node, final String... command) {
		return RestCli.run(() -> new CommandLine(Hedgehog.class), rest(node), command);
	}

	private static HedgehogCli.Result succeeded(final HedgehogCli.Result result) {
		assertThat(result.out() + result.err(), result.exitCode(), is(0));
		result.assertNoStackTrace();
		return result;
	}

	/* The first member grows the mint spork by one entry, over the proposal that waits if there is one; gives the
	   digest of the proposal as the node now holds it */
	private String propose(final String address, final String option, final long number, final String amount) {
		final Matcher digest = DIGEST.matcher(succeeded(cli(PROPOSING, "gridspork-grow", "-k",
			FIRST_MEMBER.getPrivateKey(), "-D", amount, "mint-storage", "--address", address, option,
			String.valueOf(number))).out());

		assertThat("a digest in the answer", digest.find(), is(true));
		return digest.group(1);
	}

	private static void onEveryNode(final IntConsumer check) {
		IntStream.range(0, NODES).forEach(check);
	}

	private Optional<BigDecimal> legacyOn(final int node, final String address) {
		return JanusView.legacy(rest(node), address);
	}

	private static void assertCoins(final String what, final Optional<BigDecimal> seen, final String coins) {
		assertThat(what, seen.isPresent(), is(true));
		assertThat(what, seen.get(), comparesEqualTo(new BigDecimal(coins)));
	}

	@Example
	public void shouldShowAMintCosignedByTwoBoardMembersInTheWalletOfItsHolder() {
		assertThat("a type the release leaves off", SporkRelease.isTaken(Type.LEDGER_FEE), is(false));
		installTheSnapshot();
		mesh();
		holdTheMintSpork();

		final long future = Instant.now().getEpochSecond() + 30 * DAY;

		propose(legacy(HOLDER), "--height", TIP_HEIGHT + 1_000, "5");
		propose(legacy(NEWCOMER), "--height", TIP_HEIGHT + 1, "1.5");
		propose(legacy(LATECOMER), "--height", TIP_HEIGHT, "7");

		final String digest = propose(EVM, "--time", future, "3.25");

		/* A proposal alone shows the wallet nothing */
		onEveryNode(node -> {
			assertCoins("holder on node " + node, legacyOn(node, legacy(HOLDER)), "12");
			assertThat("newcomer on node " + node, legacyOn(node, legacy(NEWCOMER)), equalTo(Optional.empty()));
			assertThat("new address on node " + node, JanusView.promised(rest(node), EVM),
				equalTo(Optional.empty()));
		});

		await("the proposal reaches the node of the second member").atMost(PATIENCE).until(() ->
			cli(COSIGNING, "gridspork-pending").out().contains(digest));

		assertThat(succeeded(cli(COSIGNING, "gridspork-cosign", "-k", SECOND_MEMBER.getPrivateKey(), digest)).out(),
			containsString("Co-signed " + digest));

		await("every node holds the co-signed spork").atMost(PATIENCE).until(() -> IntStream.range(0, NODES)
			.allMatch(node -> stored(node, Type.MINT_STORAGE).<MintStorage.SporkData>getData().getMints()
				.size() == 5));

		onEveryNode(node -> {
			/* Scheduled above the tip, so not on the old chain yet, and added to what the snapshot holds */
			assertCoins("holder on node " + node, legacyOn(node, legacy(HOLDER)), "17");
			assertCoins("newcomer on node " + node, legacyOn(node, legacy(NEWCOMER)), "1.5");

			/* At the tip, so in the snapshot balance already, which holds nothing for it */
			assertThat("latecomer on node " + node, legacyOn(node, legacy(LATECOMER)), equalTo(Optional.empty()));

			assertCoins("new address on node " + node, JanusView.promised(rest(node), EVM), "3.25");
			assertCoins("new address at /bootstrap on node " + node, legacyOn(node, EVM), "3.25");
		});
	}
}
