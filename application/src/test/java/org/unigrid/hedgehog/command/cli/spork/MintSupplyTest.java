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

import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.BeforeTry;
import net.jqwik.api.lifecycle.PropagationMode;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.lessThan;
import org.unigrid.hedgehog.command.ExitCode;
import org.unigrid.hedgehog.command.HedgehogCli;
import org.unigrid.hedgehog.command.cli.SporkCommands;
import static org.unigrid.hedgehog.command.cli.SporkCommands.PROPOSER;
import static org.unigrid.hedgehog.command.cli.SporkCommands.STRANGER;
import static org.unigrid.hedgehog.command.cli.SporkCommands.proposal;
import static org.unigrid.hedgehog.command.cli.SporkCommands.proposed;
import static org.unigrid.hedgehog.command.cli.SporkCommands.refusal;
import static org.unigrid.hedgehog.command.cli.SporkCommands.refusing;
import static org.unigrid.hedgehog.command.cli.SporkCommands.rejecting;
import static org.unigrid.hedgehog.command.cli.SporkCommands.rejection;
import static org.unigrid.hedgehog.command.cli.SporkCommands.stored;
import static org.unigrid.hedgehog.command.cli.SporkCommands.subcommand;
import static org.unigrid.hedgehog.command.cli.SporkCommands.tree;
import org.unigrid.hedgehog.command.util.FakeSporkNode;
import org.unigrid.hedgehog.command.util.RestCommandFixture;
import org.unigrid.hedgehog.command.util.RestCommandFixture.Answer;
import org.unigrid.hedgehog.command.util.RestCommandFixture.Request;
import org.unigrid.hedgehog.command.util.RestCommandFixture.Result;
import static org.unigrid.hedgehog.jqwik.Expect.assertThrows;
import org.unigrid.hedgehog.jqwik.MockitHook;
import org.unigrid.hedgehog.model.option.BoardKeyEnvironment;
import org.unigrid.hedgehog.model.spork.GridSpork;
import org.unigrid.hedgehog.model.spork.GridSpork.Type;
import org.unigrid.hedgehog.model.spork.MintSupply.SporkData;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;

@AddLifecycleHook(value = MockitHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class MintSupplyTest {
	private static final String NAME = "mint-supply";
	private static final String LOCATION = "/gridspork/mint-supply";

	@Provide
	public Arbitrary<String> supplies() {
		return SporkCommands.amounts();
	}

	@Provide
	public Arbitrary<String> sporks() {
		return SporkCommands.reports();
	}

	@BeforeTry
	public void fakeTheBoard() {
		SporkCommands.fakeTheBoard();
	}

	private static SporkData supplyOf(String maxSupply) {
		final SporkData data = new SporkData();

		data.setMaxSupply(new BigDecimal(maxSupply));
		return data;
	}

	private static Runnable set(String supply, String key, boolean optionsLast) {
		return optionsLast ? subcommand(new GridSporkSet(), NAME, "-D", supply, "-k", key)
			: subcommand(new GridSporkSet(), "--data", supply, "--key", key, NAME);
	}

	@Property(tries = 10)
	public void getsAndPrintsTheMintSupply(@ForAll("sporks") String spork) {
		final Result result = RestCommandFixture.run(subcommand(new GridSporkGet(), NAME), Response.ok(spork).build());

		assertThat(result.request(), equalTo(Optional.of(new Request(HttpMethod.GET, LOCATION, Optional.empty(),
			Optional.empty()))));

		assertThat(tree(result.out()), equalTo(tree(spork)));
		assertThat(result.err(), equalTo(""));
	}

	@Property(tries = 10)
	public void proposesTheSupplyOverTheStoredSporkSignedHereWithTheKey(@ForAll("supplies") String supply,
		@ForAll boolean optionsLast) {

		final GridSpork stored = stored(Type.MINT_SUPPLY, supplyOf("10"));
		final FakeSporkNode node = new FakeSporkNode().holding(stored);
		final Result result = RestCommandFixture.run(set(supply, PROPOSER.getPrivateKey(), optionsLast), node);
		final GridSpork proposal = proposed(result, node, Type.MINT_SUPPLY);

		assertThat(proposal.<SporkData>getData().getMaxSupply(), equalTo(new BigDecimal(supply)));
		assertThat(proposal.getPreviousData(), equalTo(stored.getData()));
		assertThat(proposal.getPreviousTimeStamp(), equalTo(stored.getTimeStamp()));
		assertThat(node.stored(Type.MINT_SUPPLY), equalTo(stored));
	}

	/* The new supply takes the place of the one a proposal waiting for its co-signature would set */
	@Example
	public void proposesOverTheProposalThatAwaitsItsCosignature() {
		final GridSpork stored = stored(Type.MINT_SUPPLY, supplyOf("10"));
		final FakeSporkNode node = new FakeSporkNode().holding(stored)
			.waitingOn(proposal(Type.MINT_SUPPLY, stored, supplyOf("20"), PROPOSER));
		final Result result = RestCommandFixture.run(set("30", PROPOSER.getPrivateKey(), true), node);

		assertThat(proposed(result, node, Type.MINT_SUPPLY).<SporkData>getData().getMaxSupply(),
			equalTo(new BigDecimal("30")));
	}

	@Example
	public void refusesASupplyThatNoNodeCanHoldBeforeSigningIt() {
		for (String supply : List.of("-1", "0.123456789", "1E+13", "ten")) {
			final FakeSporkNode node = new FakeSporkNode().holding(stored(Type.MINT_SUPPLY, supplyOf("10")));

			assertThat(supply, assertThrows(CommandLine.ParameterException.class, () -> RestCommandFixture.run(
				set(supply, PROPOSER.getPrivateKey(), false), node)).getMessage(), containsString("supply"));
			assertThat(supply, node.submitted(), empty());
		}
	}

	/* Whoever signs sees all of what the node holds and all of what they sign, before they sign it */
	@Example
	public void showsTheStoredAndTheProposedDataBeforeItSigns() {
		final FakeSporkNode node = new FakeSporkNode().holding(stored(Type.MINT_SUPPLY, supplyOf("1000007")));
		final String out = RestCommandFixture.run(set("2000003", PROPOSER.getPrivateKey(), true), node).out();
		final List<String> order = List.of("Stored MINT_SUPPLY data", "1000007", "Proposed MINT_SUPPLY data",
			"2000003", Status.ACCEPTED.getReasonPhrase());

		for (int i = 1; i < order.size(); i++) {
			assertThat(order.get(i), out.indexOf(order.get(i - 1)), lessThan(out.indexOf(order.get(i))));
		}
	}

	/* A node can say it holds nothing, and a first version takes the place of any other however old, so one is made
	   only when the operator says so */
	@Example
	public void makesAFirstVersionOnlyWhenToldTo() {
		final FakeSporkNode node = new FakeSporkNode();

		assertThat(assertThrows(CommandLine.ParameterException.class, () -> RestCommandFixture.run(
			set("7", PROPOSER.getPrivateKey(), true), node)).getMessage(), allOf(
			containsString("The node holds no MINT_SUPPLY spork"), containsString("--first-version")));
		assertThat(node.submitted(), empty());

		final Result result = RestCommandFixture.run(subcommand(new GridSporkSet(), NAME, "-D", "7", "-k",
			PROPOSER.getPrivateKey(), "--first-version"), node);

		assertThat(proposed(result, node, Type.MINT_SUPPLY).getPreviousTimeStamp(), equalTo(Instant.EPOCH));
		assertThat(result.out(), containsString("Making the first version of the MINT_SUPPLY spork, as the node holds"
			+ " none"));
	}

	@Example
	public void takesTheKeyFromTheEnvironment() {
		final FakeSporkNode node = new FakeSporkNode();

		BoardKeyEnvironment.holds(PROPOSER.getPrivateKey());
		proposed(RestCommandFixture.run(subcommand(new GridSporkSet(), "-D", "7", "--first-version", NAME), node),
			node, Type.MINT_SUPPLY);

		assertThat(refusal(set("7", PROPOSER.getPrivateKey(), true)), containsString("-k and $HEDGEHOG_BOARD_KEY"));
	}

	@Example
	public void refusesWithoutAKeyOfTheBoardBeforeAskingTheNode() {
		assertThat(refusal(subcommand(new GridSporkSet(), "-D", "1", NAME)), containsString("A board key is needed"));
	}

	/* A key that the board added since the release is one of them, so a key is judged by the board keys of the node */
	@Example
	public void refusesAKeyThatIsNoBoardKeyOnceItKnowsTheBoardKeysOfTheNode() {
		assertThat(SporkCommands.refusalOnceAsked(set("1", STRANGER.getPrivateKey(), false), new FakeSporkNode()),
			containsString("not one of the current"));
	}

	@Example
	public void requiresASupply() {
		assertThrows(CommandLine.MissingParameterException.class,
			() -> subcommand(new GridSporkSet(), "-k", "key", NAME));
	}

	@Example
	public void refusesToRunUnderAnUnknownCommand() {
		final CommandSpec unknown = CommandSpec.create().addSubcommand(NAME, new CommandLine(new MintSupply()));

		assertThrows(UnsupportedOperationException.class, () -> subcommand(unknown, NAME).run());
	}

	/* As the shell sees it: through the command line of the application */
	private static int exitCodeOf(Answer node, String... arguments) {
		final AtomicReference<HedgehogCli.Result> cli = new AtomicReference<>();

		RestCommandFixture.run(() -> cli.set(HedgehogCli.run(arguments)), node);
		return cli.get().exitCode();
	}

	@Property(tries = 4)
	public void exitsWithWhatTheProposalCameTo(@ForAll("supplies") String supply, @ForAll boolean refused) {
		final FakeSporkNode node = new FakeSporkNode().holding(stored(Type.MINT_SUPPLY, supplyOf("10")));

		assertThat(exitCodeOf(refused ? refusing(node) : node, "cli", "gridspork-set", "--data", supply, "--key",
			PROPOSER.getPrivateKey(), NAME), equalTo(refused ? ExitCode.FAILED : ExitCode.OK));
	}

	/* The node says why it turned a proposal down in the body of its answer, which the status line does not say */
	@Example
	public void showsWhyTheNodeTurnedTheProposalDown() {
		final FakeSporkNode node = new FakeSporkNode().holding(stored(Type.MINT_SUPPLY, supplyOf("10")));
		final String reason = "This node takes no MINT_SUPPLY spork";
		final Result result = RestCommandFixture.run(set("20", PROPOSER.getPrivateKey(), true), rejecting(node, reason));

		assertThat(result.err().lines().toList(), equalTo(List.of(rejection(reason))));
	}

	/* A node that does not answer is reported by the client as an exception of its own: the command says so in a line */
	@Example
	public void saysInOneLineThatTheNodeCannotBeReached() {
		final AtomicReference<HedgehogCli.Result> cli = new AtomicReference<>();

		RestCommandFixture.run(() -> cli.set(HedgehogCli.run("cli", "gridspork-set", "--data", "7", "--key",
			PROPOSER.getPrivateKey(), NAME)), RestCommandFixture.unreachable(new ConnectException("Connection refused")));

		cli.get().assertNoStackTrace();
		assertThat(cli.get().out(), equalTo(""));
		assertThat(cli.get().err().lines().toList(), equalTo(List.of("Could not reach the node at "
			+ RestCommandFixture.HOST + ":" + RestCommandFixture.PORT + ": ConnectException: Connection refused")));

		assertThat(cli.get().exitCode(), equalTo(ExitCode.FAILED));
	}

	@Property(tries = 4)
	public void exitsWithWhatTheReadCameTo(@ForAll("sporks") String spork, @ForAll boolean found) {
		final Response answer = Response.status(found ? Status.OK : Status.NOT_FOUND).entity(spork).build();

		assertThat(exitCodeOf(request -> answer, "cli", "gridspork-get", NAME),
			equalTo(found ? ExitCode.OK : ExitCode.FAILED));
	}
}
