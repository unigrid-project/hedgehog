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

package org.unigrid.hedgehog.command.cli.ledger;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import java.nio.file.FileSystem;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.SneakyThrows;
import net.jqwik.api.Example;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.PropagationMode;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.equalTo;
import static org.unigrid.hedgehog.command.cli.ledger.FakeLedgerNode.accepted;
import static org.unigrid.hedgehog.command.cli.ledger.LedgerCommandFixtures.CHAIN_ID;
import static org.unigrid.hedgehog.command.cli.ledger.LedgerCommandFixtures.ID;
import static org.unigrid.hedgehog.command.cli.ledger.LedgerCommandFixtures.SEED;
import static org.unigrid.hedgehog.command.cli.ledger.LedgerCommandFixtures.UNREADABLE;
import static org.unigrid.hedgehog.command.cli.ledger.LedgerCommandFixtures.runAgainst;
import org.unigrid.hedgehog.command.ExitCode;
import org.unigrid.hedgehog.command.cli.ledger.LedgerCommandFixtures.Outcome;
import org.unigrid.hedgehog.command.util.RestCommandFixture.Request;
import org.unigrid.hedgehog.jqwik.MockitHook;
import org.unigrid.hedgehog.ledger.Ed25519;
import org.unigrid.hedgehog.ledger.WireCodec;
import org.unigrid.hedgehog.server.rest.entity.LedgerAccount;
import org.unigrid.hedgehog.server.rest.entity.LedgerInfo;
import org.unigrid.hedgehog.server.rest.entity.LedgerSubmission;
import org.unigrid.hedgehog.server.rest.entity.LedgerSubmitted;
import static org.unigrid.hedgehog.service.ledger.LedgerKeyFixtures.KEY_FILE;
import org.unigrid.hedgehog.service.ledger.LedgerKeyFixtures;
import org.unigrid.hedgehog.service.ledger.LegacyWallet;

/* What transfer, vote and claim have in common: a node that cannot prove who it is must not be the one to say what
   is signed, so where the node is not on this machine the chain is named by the person and what is signed is shown
   before the node answers, and whatever a node answers, the command ends with a line and no stack trace */
@AddLifecycleHook(value = MockitHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class LedgerSigningCommandsTest {
	private static final String ACCOUNT = "ab".repeat(32);
	private static final LegacyWallet WALLET = new LegacyWallet(7, true);
	private static final String REMOTE = "192.0.2.7";
	private static final String REASON = "Balance does not cover the transfer";
	private static final String ESCAPES = "\u001b[31mred\u001b[0m\ttab\nnext\u0007";
	private static final String PRINTABLE = "[31mred[0m\ttabnext";

	private record Command(List<String> arguments, String signed) { }

	private static Command transfer() {
		return new Command(List.of("transfer", "--key", KEY_FILE, "--to", ACCOUNT, "--amount", "1.5", "--fee",
			"0.001", "--nonce", "7"), "Signed for chain " + CHAIN_ID + ": transfer 1.50000000 to " + ACCOUNT
			+ " fee 0.00100000 nonce 7");
	}

	private static Command vote() {
		return new Command(List.of("vote", "--key", KEY_FILE, "--candidate", ACCOUNT, "--add"),
			"Signed for chain " + CHAIN_ID + ": vote to add " + ACCOUNT + " in round 7");
	}

	private static Command claim() {
		final String text = "claim " + CHAIN_ID + " " + ACCOUNT;

		return new Command(List.of("claim", "--address", WALLET.base58(), "--to", ACCOUNT, "--signature",
			Base64.getEncoder().encodeToString(WALLET.sign(text))),
			"Signed for chain " + CHAIN_ID + ": claim of " + WALLET.base58() + " to " + ACCOUNT);
	}

	private static List<Command> commands() {
		return List.of(transfer(), vote(), claim());
	}

	private static Response info(final String chainId, final Long round, final List<String> validators) {
		return Response.ok(new LedgerInfo(true, false, "", true, true, chainId, 3, "22".repeat(64), "12.50000000", round,
			LedgerCommandFixtures.ROUND_ENDS, validators, validators, "0.00100000", 0, List.of(), List.of())).build();
	}

	private static Response info() {
		return info(CHAIN_ID, 7L, List.of(Ed25519.publicKey(SEED).toString()));
	}

	private static Response account(final Long nonce) {
		return Response.ok(new LedgerAccount(ACCOUNT, "account", "10.00000000", nonce, "10.00000000", null, null))
			.build();
	}

	private static Response refused() {
		return Response.status(Status.CONFLICT).entity(new LedgerSubmitted(false, ID, REASON)).build();
	}

	@SneakyThrows
	private static Outcome run(final String host, final Response info, final Response account,
		final Response submitted, final Command command, final String... more) {

		try (FileSystem fs = LedgerKeyFixtures.posixFileSystem()) {
			LedgerKeyFixtures.writeSeed(fs, SEED);

			return runAgainst(new FakeLedgerNode(host, info, account, submitted), fs, command.arguments().get(0),
				Stream.concat(command.arguments().stream().skip(1), Stream.of(more)).toArray(String[]::new));
		}
	}

	private static Outcome run(final String host, final Response info, final Response submitted,
		final Command command) {

		return run(host, info, account(0L), submitted, command);
	}

	private static Outcome run(final String host, final Response submitted, final Command command,
		final String... more) {

		return run(host, info(), account(0L), submitted, command, more);
	}

	private static long posts(final Outcome outcome) {
		return outcome.requests().stream().filter(request -> HttpMethod.POST.equals(request.method())).count();
	}

	private static String idPosted(final Outcome outcome) {
		final Request posted = outcome.requests().stream()
			.filter(request -> HttpMethod.POST.equals(request.method())).findFirst().orElseThrow();
		final LedgerSubmission submission = (LedgerSubmission) posted.entity().orElseThrow().getEntity();

		return HexFormat.of().formatHex(WireCodec.decodeTransaction(HexFormat.of().parseHex(submission.transaction()))
			.id());
	}

	private static void assertEndsWithOneLine(final Outcome outcome, final String line) {
		assertThat(outcome.cli().exitCode(), equalTo(1));
		assertThat(outcome.cli().out(), emptyString());
		assertThat(outcome.cli().err().lines().toList(), equalTo(List.of(line)));
		assertThat(posts(outcome), equalTo(0L));
		outcome.cli().assertNoStackTrace();
	}

	@Example
	public void showsWhatWasSignedOnTheErrorStreamAndKeepsTheOutputToTheAnswer() {
		for (final Command command : commands()) {
			final Outcome outcome = run(FakeLedgerNode.LOCAL, accepted(), command);

			assertThat(outcome.cli().exitCode(), equalTo(0));
			assertThat(outcome.cli().err().lines().toList(), equalTo(List.of(command.signed())));
			assertThat(outcome.cli().out(), containsString(idPosted(outcome)));
		}
	}

	@Example
	public void saysInOneLineThatTheNodeTookAnotherTransactionThanTheOneSent() {
		for (final Command command : commands()) {
			final Outcome outcome = run(FakeLedgerNode.LOCAL, FakeLedgerNode.accepted(ID), command);

			assertThat(outcome.cli().exitCode(), equalTo(1));
			assertThat(outcome.cli().out(), emptyString());
			assertThat(outcome.cli().err().lines().toList(), equalTo(List.of(command.signed(),
				"The node answered for the transaction " + ID + " and this one is " + idPosted(outcome))));
			outcome.cli().assertNoStackTrace();
		}
	}

	@SneakyThrows
	@Example
	public void printsNothingOfTheNodeThatCouldMoveTheCursorOrRecolourTheTerminal() {
		final String error = new ObjectMapper().writeValueAsString(Map.of("error", ESCAPES));

		for (final Command command : commands()) {
			final Outcome refused = run(FakeLedgerNode.LOCAL, Response.status(Status.CONFLICT)
				.entity(new LedgerSubmitted(false, ID, ESCAPES)).build(), command);
			final Outcome errored = run(FakeLedgerNode.LOCAL, Response.status(Status.BAD_REQUEST).entity(error).build(),
				accepted(), command);

			assertThat(refused.cli().err().lines().toList(), equalTo(List.of(command.signed(), PRINTABLE)));
			assertThat(errored.cli().err().lines().toList(), equalTo(List.of(PRINTABLE)));
			assertThat(shown(refused.cli().err()).noneMatch(LedgerSigningCommandsTest::isStray), equalTo(true));
			assertThat(shown(errored.cli().err()).noneMatch(LedgerSigningCommandsTest::isStray), equalTo(true));
		}
	}

	/* The line separator of the platform ends a line, whatever its characters */
	private static IntStream shown(final String text) {
		return text.replace(System.lineSeparator(), "\n").chars();
	}

	private static boolean isStray(final int character) {
		return Character.isISOControl(character) && character != '\t' && character != '\n';
	}

	@Example
	public void saysRefusedWhereTheNodeRefusesWithoutAReason() {
		for (final Command command : commands()) {
			final Outcome outcome = run(FakeLedgerNode.LOCAL, Response.status(Status.CONFLICT)
				.entity(new LedgerSubmitted(false, ID, null)).build(), command);

			assertThat(outcome.cli().err().lines().toList(), equalTo(List.of(command.signed(), "refused")));
		}
	}

	@Example
	public void showsWhatWasSignedBeforeTheNodeSaysAnythingOfIt() {
		for (final Command command : commands()) {
			final Outcome outcome = run(FakeLedgerNode.LOCAL, refused(), command);

			assertThat(outcome.cli().exitCode(), equalTo(1));
			assertThat(outcome.cli().err().lines().toList(), equalTo(List.of(command.signed(), REASON)));
			assertThat(outcome.cli().out(), emptyString());
		}
	}

	@Example
	public void asksForTheChainOfANodeThatIsNotOnThisMachineAndDoesNotConnectWithoutIt() {
		for (final Command command : commands()) {
			final Outcome outcome = run(REMOTE, accepted(), command);

			assertThat(outcome.cli().exitCode(), equalTo(2));
			assertThat(outcome.cli().err(), containsString("Pass --chain: a node at " + REMOTE
				+ " cannot prove which chain it is on; `cli ledger info` on a node you trust shows it"));
			assertThat(outcome.cli().out(), emptyString());
			assertThat(outcome.connected(), equalTo(false));
			assertThat(outcome.requests().isEmpty(), equalTo(true));
			outcome.cli().assertNoStackTrace();
		}
	}

	@Example
	public void goesAheadWhereTheChainOfANodeThatIsNotOnThisMachineIsGiven() {
		for (final Command command : commands()) {
			final Outcome outcome = run(REMOTE, accepted(), command, "--chain", CHAIN_ID);

			assertThat(outcome.cli().exitCode(), equalTo(0));
			assertThat(posts(outcome), equalTo(1L));
		}
	}

	@Example
	public void goesAheadWithoutTheChainWhereTheNodeIsOnThisMachine() {
		for (final String host : List.of("localhost", "LOCALHOST", "127.0.0.1", "127.0.0.2", "::1")) {
			for (final Command command : commands()) {
				final Outcome outcome = run(host, accepted(), command);

				assertThat(host, outcome.cli().exitCode(), equalTo(0));
				assertThat(posts(outcome), equalTo(1L));
			}
		}
	}

	@Example
	public void saysInOneLineThatAStatusOfTheNodeIsNoStatus() {
		for (final Command command : commands()) {
			assertEndsWithOneLine(run(FakeLedgerNode.LOCAL, Response.status(599).entity("<html>").build(),
				accepted(), command), UNREADABLE + "status 599");
		}
	}

	@Example
	public void saysInOneLineThatTheChainIdOfTheNodeIsNoChainId() {
		for (final Command command : commands()) {
			for (final String odd : List.of("zz", "1", "11".repeat(63), "11".repeat(65))) {
				assertEndsWithOneLine(run(FakeLedgerNode.LOCAL, info(odd, 7L, List.of()), accepted(), command),
					UNREADABLE + "the chain id is not 128 hex characters");
			}
		}
	}

	@Example
	public void takesNoChainOptionThatIsNoChainId() {
		for (final Command command : commands()) {
			for (final String odd : List.of("", "1", "zz".repeat(64), "1".repeat(127), "11".repeat(65))) {
				final Outcome outcome = run(FakeLedgerNode.LOCAL, accepted(), command, "--chain", odd);

				assertThat(outcome.cli().exitCode(), equalTo(ExitCode.UNUSABLE));
				assertThat(outcome.cli().err(), containsString("--chain is not a chain id of 128 hex characters"));
				outcome.cli().assertNoStackTrace();
			}
		}
	}

	@Example
	public void saysInOneLineThatTheNodeLeftOutTheRoundTheValidatorsOrTheNonce() {
		final List<String> voter = List.of(Ed25519.publicKey(SEED).toString());
		final Command withoutNonce = new Command(
			transfer().arguments().subList(0, transfer().arguments().size() - 2), "");

		assertEndsWithOneLine(run(FakeLedgerNode.LOCAL, info(CHAIN_ID, null, voter), accepted(), vote()),
			UNREADABLE + "no round");
		assertEndsWithOneLine(run(FakeLedgerNode.LOCAL, info(CHAIN_ID, 7L, null), accepted(), vote()),
			UNREADABLE + "no roundValidators");
		assertEndsWithOneLine(run(FakeLedgerNode.LOCAL, info(), account(null), accepted(), withoutNonce),
			UNREADABLE + "no nonce");
	}
}
