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

package org.unigrid.hedgehog.model.spork.content;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import net.jqwik.api.Example;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.unigrid.hedgehog.jqwik.Expect.assertThrows;
import org.unigrid.hedgehog.model.Address;
import org.unigrid.hedgehog.model.bootstrap.LegacyAddress;
import org.unigrid.hedgehog.model.spork.MintStorage;
import org.unigrid.hedgehog.model.spork.MintStorage.SporkData.Location;
import org.unigrid.hedgehog.model.spork.MintSupply;

/* The maximum supply bounds the mints that are still to be made. A mint of the old chain at or below its tip is made
   already, so it is no part of what is still to come, while an EVM address or a ledger account has no old height and
   always counts. A version that promises no more than the stored one did renews or lowers it, which always passes. */
public class MintCapTest {
	private static final int TIP = 1_000;
	private static final int TIME = 1_900_000_000;
	private static final String OLD = LegacyAddress.encode(new byte[20]);
	private static final String ACCOUNT = "ab".repeat(32);
	private static final String EVM = "0x" + "ab".repeat(20);

	private static MintSupply supply(String maximum) {
		final MintSupply spork = new MintSupply();

		spork.<MintSupply.SporkData>getData().setMaxSupply(new BigDecimal(maximum));
		return spork;
	}

	private static MintStorage mintsOf(Map<Location, BigDecimal> mints) {
		final MintStorage spork = new MintStorage();

		spork.<MintStorage.SporkData>getData().getMints().putAll(mints);
		return spork;
	}

	private static MintStorage mintsOf(String address, int number, String amount) {
		return mintsOf(Map.of(new Location(new Address(address), number), new BigDecimal(amount)));
	}

	private static String refusal(MintStorage proposed, MintStorage stored, MintSupply supply, Optional<Integer> tip) {
		return assertThrows(IllegalArgumentException.class,
			() -> MintCap.require(proposed, stored, supply, tip)).getMessage();
	}

	@Example
	public void boundsNothingWithoutAMaximumSupply() {
		MintCap.require(mintsOf(OLD, TIP + 1, "1000000"), null, null, Optional.of(TIP));
	}

	/* A mint of the old chain at or below its tip is part of the snapshot balances, so it is not counted again */
	@Example
	public void doesNotCountAnOldMintAtOrBelowTheTip() {
		final MintStorage proposed = mintsOf(Map.of(
			new Location(new Address(OLD), TIP - 1), new BigDecimal("500"),
			new Location(new Address(OLD), TIP), new BigDecimal("500"),
			new Location(new Address(OLD), TIP + 1), new BigDecimal("10")));

		MintCap.require(proposed, null, supply("10"), Optional.of(TIP));
	}

	@Example
	public void refusesWhenTheOldMintsAboveTheTipExceedTheMaximum() {
		final MintStorage proposed = mintsOf(Map.of(
			new Location(new Address(OLD), TIP), new BigDecimal("500"),
			new Location(new Address(OLD), TIP + 1), new BigDecimal("11")));

		final String message = refusal(proposed, null, supply("10"), Optional.of(TIP));

		assertThat(message, containsString("above the maximum supply"));
		assertThat(message, containsString("11"));
	}

	@Example
	public void countsEveryMintToAnAccountOrAnEvmAddressWhateverTheTip() {
		final MintStorage proposed = mintsOf(Map.of(
			new Location(new Address(ACCOUNT), TIME), new BigDecimal("6"),
			new Location(new Address(EVM), TIME), new BigDecimal("5")));

		assertThat(refusal(proposed, null, supply("10"), Optional.of(TIP)), containsString("11"));
	}

	/* Without a snapshot a node cannot tell which mints are made, so every one counts */
	@Example
	public void countsEverythingWithoutATip() {
		final MintStorage proposed = mintsOf(OLD, TIP - 1, "11");

		assertThat(refusal(proposed, null, supply("10"), Optional.empty()), containsString("11"));
		MintCap.require(proposed, null, supply("11"), Optional.empty());
	}

	@Example
	public void passesWhenTheProposalPromisesNoMoreThanTheStoredOne() {
		final MintStorage stored = mintsOf(OLD, TIP + 1, "50");

		MintCap.require(mintsOf(OLD, TIP + 1, "50"), stored, supply("10"), Optional.of(TIP));
		MintCap.require(mintsOf(OLD, TIP + 1, "5"), stored, supply("10"), Optional.of(TIP));
	}

	@Example
	public void refusesWhenTheProposalRaisesWhatTheStoredOnePromised() {
		final MintStorage stored = mintsOf(OLD, TIP + 1, "50");

		assertThat(refusal(mintsOf(OLD, TIP + 1, "51"), stored, supply("10"), Optional.of(TIP)),
			containsString("51"));
	}
}
