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
import java.util.Objects;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.Validate;
import org.unigrid.hedgehog.model.bootstrap.MintEntry;
import org.unigrid.hedgehog.model.spork.GridSpork;
import org.unigrid.hedgehog.model.spork.MintStorage;
import org.unigrid.hedgehog.model.spork.MintStorage.SporkData.Location;
import org.unigrid.hedgehog.model.spork.MintSupply;

/* The maximum supply as a bound on what the mint spork promises and has yet to be made. A mint of the old chain at or
   below its tip is made already and part of the snapshot balances, so it is not counted again. A new version that
   promises more than the maximum is refused only when it also promises more than the stored one did, so that one that
   renews or lowers the promises always passes. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class MintCap {
	/* With no maximum supply spork there is no bound. With no tip, which a node without a snapshot has not, every mint
	   counts, as such a node cannot tell which are made. */
	public static void require(final GridSpork proposed, final GridSpork stored, final MintSupply supply,
		final Optional<Integer> tip) {

		if (Objects.isNull(supply)) {
			return;
		}

		final BigDecimal maximum = supply.<MintSupply.SporkData>getData().getMaxSupply();
		final BigDecimal promised = pending(proposed, tip);

		Validate.isTrue(promised.compareTo(maximum) <= 0 || promised.compareTo(pending(stored, tip)) <= 0,
			"The mints still to be made would add up to %s, above the maximum supply of %s",
			promised.toPlainString(), maximum.toPlainString());
	}

	private static BigDecimal pending(final GridSpork spork, final Optional<Integer> tip) {
		if (Objects.isNull(spork)) {
			return BigDecimal.ZERO;
		}

		return spork.<MintStorage.SporkData>getData().getMints().entrySet().stream()
			.filter(mint -> !isMade(mint.getKey(), tip)).map(mint -> mint.getValue())
			.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/* Only a mint placed by a height of the old chain can lie in its past */
	private static boolean isMade(final Location location, final Optional<Integer> tip) {
		return !MintEntry.takesTime(location.getAddress().getWif())
			&& tip.filter(height -> location.getHeight() <= height).isPresent();
	}
}
