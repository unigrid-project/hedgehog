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

package org.unigrid.hedgehog.ledger;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.EdgeCasesMode;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.unigrid.hedgehog.ledger.Expect.assertThrows;
import static org.unigrid.hedgehog.ledger.LedgerFixtures.*;

public class LedgerRefusedBlockTest {
	/* Somebody the ledger knows nothing of */
	private static final byte[] STRANGER = seed(99);

	/* A block with one thing wrong and the reason it is refused for, which shows that it was that one thing. It is
	   signed only when it is asked for, as that is what costs time. */
	private record Flawed(Supplier<Block> block, String reason, boolean refusedAsProposal) {
	}

	/* The validators that signed the sound block sign this one as well, so the signatures are not what is wrong */
	private static Block signedAgain(LedgerScript.Draft draft, Block.BlockBuilder changed) {
		final List<AccountKey> signers = draft.block().getEndorsements().stream().map(Endorsement::signer).toList();

		return LedgerScript.signed(changed.build(), signers, draft.before().chainId());
	}

	private static Flawed proposal(LedgerScript.Draft draft, Block.BlockBuilder changed, String reason) {
		return new Flawed(() -> signedAgain(draft, changed), reason, true);
	}

	private static byte[] withOneBitFlipped(byte[] bytes, int bit) {
		final byte[] flipped = bytes.clone();

		flipped[bit / Byte.SIZE % bytes.length] ^= (byte) (1 << bit % Byte.SIZE);
		return flipped;
	}

	private static <T> List<T> with(List<T> all, int index, T added) {
		final List<T> more = new ArrayList<>(all);

		more.add(index, added);
		return more;
	}

	/* A later time is left out, as are other transactions that lead to the same state and the certificate of another
	   quorum: a block with one of those is as good as the first */
	private static Stream<Flawed> wrongHeaders(LedgerScript.Draft draft, int pick) {
		final Block sound = draft.block();
		final AccountKey anotherProposer = draft.before().validators().stream()
			.filter(key -> !key.equals(sound.getProposer())).findFirst().orElse(Ed25519.publicKey(STRANGER));

		return Stream.of(
			proposal(draft, sound.toBuilder().height(sound.getHeight() + 1 + pick), "Expected height"),
			proposal(draft, sound.toBuilder().height(sound.getHeight() - 1), "Expected height"),
			proposal(draft, sound.toBuilder().previousHash(withOneBitFlipped(sound.getPreviousHash(), pick)),
				"Previous hash is not the tip"),
			proposal(draft, sound.toBuilder().proposer(anotherProposer), "not from the proposer of this height"),
			proposal(draft, sound.toBuilder().time(draft.before().time() - 1 - pick), "older than the tip"),
			proposal(draft, sound.toBuilder().stateRoot(withOneBitFlipped(sound.getStateRoot(), pick)),
				"State root does not match"),
			proposal(draft,
				sound.toBuilder().transactionRoot(withOneBitFlipped(sound.getTransactionRoot(), pick)),
				"Transaction root does not match"));
	}

	private static String reasonToRefuseASecond(Transaction transaction) {
		return switch (transaction) {
			case Mint mint -> "Reference already used";
			case Transfer transfer -> "but the next is";
			case Claim claim -> "already claimed";
			case Vote vote -> "already voted on this candidate";
		};
	}

	private static Flawed proposal(LedgerScript.Draft draft, List<Transaction> transactions, String reason) {
		return proposal(draft, draft.block().toBuilder().transactions(transactions)
			.transactionRoot(Block.transactionRootOf(transactions)), reason);
	}

	/* What is wrong comes last, when everything before it in the block has been carried out. The last transaction of a
	   sound block is a mint to a key, which has a balance from then on. */
	private static Stream<Flawed> wrongTransactions(LedgerScript.Draft draft, int pick) {
		final List<Transaction> sound = draft.block().getTransactions();
		final Transaction repeated = sound.get(pick % sound.size());
		final Mint last = (Mint) sound.getLast();
		final AccountKey holder = (AccountKey) last.recipient();
		final Transfer uncovered = Transfer.signed(STRANGER, holder, 1 + pick, 0, 0, draft.before().chainId());
		final Transfer forged = new Transfer(holder, holder, 1, 0, draft.after().nonceOf(holder),
			new byte[Ed25519.SIGNATURE_SIZE]);
		final Vote forgedVote = new Vote(draft.after().validators().getFirst(), Ed25519.publicKey(STRANGER),
			Vote.Action.ADD, draft.after().round(), new byte[Ed25519.SIGNATURE_SIZE]);
		final List<Transaction> altered = with(sound.subList(0, sound.size() - 1), sound.size() - 1,
			new Mint(holder, last.amount() + 1 + pick, last.reference()));

		return Stream.of(
			proposal(draft, with(sound, sound.size(), repeated), reasonToRefuseASecond(repeated)),
			proposal(draft, with(sound, sound.size(), uncovered), "Balance does not cover the transfer"),
			proposal(draft, with(sound, sound.size(), forged), "Transfer signature is not valid"),
			proposal(draft, with(sound, sound.size(), forgedVote), "Vote signature is not valid"),
			proposal(draft, altered, "State root does not match"),
			proposal(draft, draft.block().toBuilder().transactions(altered), "Transaction root does not match"));
	}

	/* What can be wrong with the signatures that commit a block. The stranger signs the same as the others. */
	private static Stream<Flawed> wrongCertificates(Certificate sound, List<AccountKey> validators,
		Endorsement strange, int pick, BiFunction<Certificate, String, Flawed> carrying) {
		final List<Endorsement> signed = sound.endorsements();
		final int chosen = pick % signed.size();
		final int tooFew = LedgerModel.quorumOf(validators) - 1;
		final List<Endorsement> forged = new ArrayList<>(signed);

		forged.set(chosen, new Endorsement(signed.get(chosen).signer(),
			withOneBitFlipped(signed.get(chosen).signature(), pick)));
		return Stream.of(
			carrying.apply(new Certificate(sound.view(), signed.subList(0, tooFew)), " has no quorum"),
			carrying.apply(new Certificate(sound.view(), with(signed, 0, signed.getFirst())),
				" is not sorted with each signer once"),
			carrying.apply(new Certificate(sound.view(), with(signed, signed.size(), signed.getFirst())),
				" is not sorted with each signer once"),
			carrying.apply(new Certificate(sound.view(), with(signed, chosen, strange)),
				" holds a signer that is not a validator"),
			carrying.apply(new Certificate(sound.view(), forged), " holds a signature that is not valid"),
			carrying.apply(new Certificate(sound.view() + 1, signed), " holds a signature that is not valid"));
	}

	private static Endorsement strange(byte[] chainId, long height, int view, byte[] hash) {
		return new Endorsement(Ed25519.publicKey(STRANGER), Precommit.sign(STRANGER, chainId, height, view, hash));
	}

	private static Stream<Flawed> wrongLastCommits(LedgerScript.Draft draft, int pick) {
		final LedgerModel before = draft.before();
		final Block sound = draft.block();
		final Certificate commit = sound.getLastCommit();

		return before.height() == 0 ? Stream.of(proposal(draft, sound.toBuilder().lastCommit(sound.getCertificate()),
			"The first block has no last commit"))
			: wrongCertificates(commit, before.previousValidators(),
				strange(before.chainId(), before.height(), commit.view(), before.tipHash()), pick,
				(wrong, reason) -> proposal(draft, sound.toBuilder().lastCommit(wrong),
					"Last commit" + reason));
	}

	/* The same proposer has its turn again some views later. Its block is sound then, but not with the certificate of
	   an earlier view, nor with the signatures of the block it made before. */
	private static Stream<Flawed> wrongOwnCertificates(LedgerScript.Draft draft, int pick) {
		final Block sound = draft.block();
		final Certificate own = sound.getCertificate();
		final int turns = 1 + own.view() - sound.getView();
		final int laterTurn = sound.getView() + turns * draft.before().validators().size();

		return Stream.concat(Stream.of(
			new Flawed(() -> signedAgain(draft, sound.toBuilder().view(laterTurn)),
				"Certificate is from an earlier view than the block", false),
			new Flawed(() -> sound.toBuilder().view(laterTurn)
				.certificate(new Certificate(laterTurn, own.endorsements())).build(),
				"Certificate holds a signature that is not valid", false)),
			wrongCertificates(own, draft.before().validators(),
				strange(draft.before().chainId(), sound.getHeight(), own.view(), sound.hash()), pick,
				(wrong, reason) -> new Flawed(() -> sound.toBuilder().certificate(wrong).build(),
					"Certificate" + reason, false)));
	}

	private static void assertRefused(LedgerState state, LedgerModel before, Flawed flawed) {
		final Block block = flawed.block().get();
		final InvalidBlockException refused = assertThrows(InvalidBlockException.class, () -> state.apply(block));

		assertThat(refused.getMessage(), containsString(flawed.reason()));
		assertThat(state.proposalRejection(block).orElse(""),
			flawed.refusedAsProposal() ? containsString(flawed.reason()) : equalTo(""));
		before.assertHeldBy(state, LedgerScript.EVERYONE);
	}

	private static void assertOnlyTried(LedgerState state, LedgerScript.Draft draft) {
		final Block sound = draft.block();

		assertThat(state.applicable(sound.getTime(), draft.offered()), equalTo(sound.getTransactions()));
		assertThat(state.rootAfter(sound.getHeight(), sound.getTime(), sound.getTransactions()),
			equalTo(sound.getStateRoot()));
		assertThat(state.proposalRejection(sound), equalTo(Optional.empty()));
		assertThat(state.rejectionOf(sound), equalTo(Optional.empty()));
		draft.before().assertHeldBy(state, LedgerScript.EVERYONE);
	}

	@Provide
	Arbitrary<LedgerScript> chains() {
		return LedgerScript.chainsWithRoom(1, 5);
	}

	/* The last step of a chain makes the block that is spoilt, in a third of all the ways at a time. Whoever is asked to
	   sign it finds the same fault, except in the certificate, which a proposal does not have yet. */
	@Property(tries = 60, edgeCases = EdgeCasesMode.NONE)
	public void shouldRefuseABlockWithOneThingWrongAndChangeNothing(@ForAll("chains") LedgerScript script,
		@ForAll @IntRange(max = Digests.HASH_SIZE * Byte.SIZE - 1) int pick) {
		final LedgerState state = script.state(ANY_MINT);
		LedgerModel model = script.model();

		for (final LedgerScript.Step step : script.steps().subList(0, script.steps().size() - 1)) {
			final LedgerScript.Draft made = step.after(model);

			if (made.isWanted()) {
				state.apply(made.block());
				model = made.after();
			}
		}

		final LedgerScript.Step last = script.steps().getLast().and(new LedgerScript.Minting(0, 1, false));
		final LedgerScript.Draft draft = last.after(model);
		final List<Flawed> flawed = Stream.of(wrongHeaders(draft, pick), wrongTransactions(draft, pick),
			wrongLastCommits(draft, pick), wrongOwnCertificates(draft, pick)).flatMap(Function.identity())
			.toList();

		IntStream.range(0, flawed.size()).filter(i -> i % 3 == pick % 3)
			.forEach(i -> assertRefused(state, draft.before(), flawed.get(i)));
		assertOnlyTried(state, draft);

		state.apply(draft.block());
		draft.after().assertHeldBy(state, LedgerScript.EVERYONE);

		LedgerScript.require("first block", draft.before().height() == 0, 1);
		LedgerScript.require("claim", draft.taken(Claim.class).findAny().isPresent(), 1);
		LedgerScript.require("transfer", draft.taken(Transfer.class).findAny().isPresent(), 1);
		LedgerScript.require("vote", draft.taken(Vote.class).findAny().isPresent(), 1);
		LedgerScript.require("fee payout", draft.before().pool() > 0, 1);
		LedgerScript.require("change of the validators",
			!draft.after().validators().equals(draft.before().validators()), 1);
	}
}
