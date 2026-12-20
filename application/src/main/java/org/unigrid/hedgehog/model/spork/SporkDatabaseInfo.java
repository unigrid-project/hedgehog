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

package org.unigrid.hedgehog.model.spork;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.unigrid.hedgehog.model.util.ExceptionUtil;

@Data
@NoArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class SporkDatabaseInfo implements Serializable {
	public static final String LASTCHANGED_NEVER = "never";

	private Overview<Integer, String> mintStorageEntries = new Overview(0, LASTCHANGED_NEVER);
	private Overview<BigDecimal, String> mintSupply = new Overview(BigDecimal.ZERO, LASTCHANGED_NEVER);
	private Overview<Integer, String> vestingStoragEntries = new Overview(0, LASTCHANGED_NEVER);

	/* Null, and so left out of the JSON, for a type that this node does not take (SporkRelease) */
	private Overview<Void, String> storage;
	private Overview<Integer, String> ledgerBlacklistEntries;
	private Overview<Void, String> ledgerFee;
	private Overview<Void, String> communication;
	private Overview<Integer, String> legacyWhiteListEntries;
	private Overview<Void, String> statisticsPubKey;
	private Overview<Integer, String> boardKeyChanges;

	/* The sporks that the node holds and that count for nothing, as a key that signed them is switched off */
	private Set<GridSpork.Type> notCounting = new TreeSet<>();

	public SporkDatabaseInfo(SporkDatabase sporkDatabase) {
		SporkRelease.types().stream().filter(type -> Objects.nonNull(sporkDatabase.get(type)))
			.filter(type -> Objects.isNull(sporkDatabase.counting(type))).forEach(notCounting::add);

		mintStorageEntries = overviewOf(sporkDatabase, GridSpork.Type.MINT_STORAGE, 0,
			(MintStorage.SporkData data) -> data.getMints().size());
		mintSupply = overviewOf(sporkDatabase, GridSpork.Type.MINT_SUPPLY, BigDecimal.ZERO,
			(MintSupply.SporkData data) -> Objects.requireNonNull(data.getMaxSupply()));
		vestingStoragEntries = overviewOf(sporkDatabase, GridSpork.Type.VESTING_STORAGE, 0,
			(VestingStorage.SporkData data) -> data.getVestingAddresses().size());
		storage = changeOf(sporkDatabase, GridSpork.Type.STORAGE);
		ledgerBlacklistEntries = overviewOf(sporkDatabase, GridSpork.Type.LEDGER_BLACKLIST, 0,
			(LedgerBlacklist.SporkData data) -> data.getLegacyAddresses().size());
		ledgerFee = changeOf(sporkDatabase, GridSpork.Type.LEDGER_FEE);
		communication = changeOf(sporkDatabase, GridSpork.Type.COMMUNICATION);
		legacyWhiteListEntries = overviewOf(sporkDatabase, GridSpork.Type.LEGACY_WHITELIST, 0,
			(LegacyWhiteList.SporkData data) -> data.getApprovedLegacyAddresses().size());
		statisticsPubKey = changeOf(sporkDatabase, GridSpork.Type.STATISTICS_PUBKEY);
		boardKeyChanges = overviewOf(sporkDatabase, GridSpork.Type.BOARD_KEYS, 0,
			(BoardKeys.SporkData data) -> data.getChanges().size());
	}

	private static <T, C extends ChunkData> Overview<T, String> overviewOf(SporkDatabase db, GridSpork.Type type,
		T none, Function<C, T> amountOf) {
		if (!SporkRelease.isTaken(type)) {
			return null;
		}

		final Overview<T, String> overview = new Overview<>(none, LASTCHANGED_NEVER);

		SporkRelease.stored(db, type).ifPresent(spork -> ExceptionUtil.swallow(() -> {
			final C data = spork.getData();

			overview.amount = amountOf.apply(data);
			overview.lastChanged = spork.getTimeStamp().toString();
		}, NullPointerException.class));

		return overview;
	}

	private static Overview<Void, String> changeOf(SporkDatabase db, GridSpork.Type type) {
		return overviewOf(db, type, null, data -> null);
	}

	@Data
	@NoArgsConstructor
	@AllArgsConstructor
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public static class Overview<T, D> {
		private T amount;
		private D lastChanged;
	}
}
