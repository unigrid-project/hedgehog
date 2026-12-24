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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.EdgeCasesMode;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.unigrid.hedgehog.ledger.Expect.assertThrows;

public class LedgerConservationTest {
	/* What the chains must contain, each in at least this many of a hundred */
	private enum Event {
		TRANSFER(50, draft -> draft.taken(Transfer.class).findAny().isPresent()),
		CLAIM(50, draft -> draft.taken(Claim.class).findAny().isPresent()),
		CLAIM_OF_MORE_THAN_THE_SNAPSHOT(1, draft -> draft.taken(Claim.class)
			.anyMatch(claim -> draft.before().balanceOf(claim.address()) > 0)),
		MINT_TO_A_CLAIMED_ADDRESS(1, draft -> draft.taken(Mint.class)
			.anyMatch(mint -> draft.before().isClaimed(mint.recipient()))),
		TRANSFER_TO_A_CLAIMED_ADDRESS(1, draft -> draft.taken(Transfer.class)
			.anyMatch(transfer -> draft.before().isClaimed(transfer.recipient()))),
		MINT_ABOVE_THE_LARGEST_SUPPLY(1, draft -> draft.offered().stream().filter(Mint.class::isInstance)
			.anyMatch(mint -> !draft.after().references().contains(((Mint) mint).reference()))),
		VOTE(50, draft -> draft.taken(Vote.class).findAny().isPresent()),
		LARGER_SET(35, draft -> draft.after().validators().size() > draft.before().validators().size()),
		SMALLER_SET(1, draft -> draft.after().validators().size() < draft.before().validators().size()),
		MISSING_SIGNER(10, draft -> draft.block().getEndorsements().size() < draft.before().validators().size()),
		FEE_PAYOUT(50, draft -> draft.before().pool() > 0),
		UNEVEN_FEE_PAYOUT(30, draft -> draft.before().pool() % Math.max(1,
			draft.before().certificate().endorsements().size()) > 0),
		EMPTY_BLOCK(10, draft -> draft.block().getTransactions().isEmpty());

		private final double leastPercentage;
		private final Predicate<LedgerScript.Draft> seen;

		Event(double leastPercentage, Predicate<LedgerScript.Draft> seen) {
			this.leastPercentage = leastPercentage;
			this.seen = seen;
		}
	}

	@Provide
	Arbitrary<LedgerScript> chains() {
		return LedgerScript.chains(3, 9);
	}

	/* The policy of the node lets everything into a block it makes and then refuses all of it, which changes nothing: a
	   certified block stands whatever the policy of a node is */
	@Property(tries = 100, edgeCases = EdgeCasesMode.NONE)
	public void shouldHoldWhatTheMoneyRulesSayWhateverIsSent(@ForAll("chains") LedgerScript script) {
		final AtomicBoolean open = new AtomicBoolean();
		final LedgerState state = script.state(TestAuthority.open().withMints((mint, time) -> open.get())
			.withClaims(claim -> open.get()).withTransfers(transfer -> open.get()));
		final List<LedgerScript.Draft> chain = new ArrayList<>();
		LedgerModel model = script.model();

		for (final LedgerScript.Step step : script.steps()) {
			final LedgerScript.Draft draft = step.after(model);
			final Block block = draft.block();

			open.set(true);
			assertThat(state.applicable(block.getTime(), draft.offered()), equalTo(block.getTransactions()));
			open.set(false);

			if (draft.isWanted()) {
				state.apply(block);
				model = draft.after();
				chain.add(draft);
			} else {
				assertThat(assertThrows(InvalidBlockException.class, () -> state.apply(block)).getMessage(),
					containsString("A block holds 1 to"));
			}

			model.assertHeldBy(state, LedgerScript.EVERYONE);
		}

		for (final Event event : Event.values()) {
			LedgerScript.require(event.name(), chain.stream().anyMatch(event.seen), event.leastPercentage);
		}
	}
}
