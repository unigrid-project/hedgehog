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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import lombok.SneakyThrows;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.domains.Domain;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.PropagationMode;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import org.unigrid.hedgehog.jqwik.NotNull;
import org.unigrid.hedgehog.jqwik.RestoreOptionsHook;
import org.unigrid.hedgehog.jqwik.SuiteDomain;
import org.unigrid.hedgehog.model.JsonConfiguration;
import org.unigrid.hedgehog.model.option.OptionsCli;
import org.unigrid.hedgehog.model.spork.GridSpork.Type;
import org.unigrid.hedgehog.model.spork.SporkDatabaseInfo.Overview;

@AddLifecycleHook(value = RestoreOptionsHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class SporkDatabaseInfoTest extends BaseSporkDatabaseTest {
	private static final List<String> DAEMON = List.of("daemon");

	private static void run(final boolean preview) {
		if (preview) {
			OptionsCli.parse(DAEMON, "--preview");
		} else {
			OptionsCli.parse(DAEMON);
		}
	}

	private static Overview<?, String> overviewOf(SporkDatabaseInfo info, Type type) {
		return switch (type) {
			case MINT_STORAGE -> info.getMintStorageEntries();
			case MINT_SUPPLY -> info.getMintSupply();
			case VESTING_STORAGE -> info.getVestingStoragEntries();
			case STORAGE -> info.getStorage();
			case LEDGER_BLACKLIST -> info.getLedgerBlacklistEntries();
			case LEDGER_FEE -> info.getLedgerFee();
			case COMMUNICATION -> info.getCommunication();
			case LEGACY_WHITELIST -> info.getLegacyWhiteListEntries();
			case STATISTICS_PUBKEY -> info.getStatisticsPubKey();
			case BOARD_KEYS -> info.getBoardKeyChanges();
			case UNDEFINED -> null;
		};
	}

	private static Object noneOf(Type type) {
		return switch (type) {
			case MINT_STORAGE, VESTING_STORAGE, LEDGER_BLACKLIST, LEGACY_WHITELIST, BOARD_KEYS -> 0;
			case MINT_SUPPLY -> BigDecimal.ZERO;
			case STORAGE, LEDGER_FEE, COMMUNICATION, STATISTICS_PUBKEY, UNDEFINED -> null;
		};
	}

	private static Object amountOf(GridSpork spork) {
		return switch (spork.getType()) {
			case MINT_STORAGE -> spork.<MintStorage.SporkData>getData().getMints().size();
			case MINT_SUPPLY -> spork.<MintSupply.SporkData>getData().getMaxSupply();
			case VESTING_STORAGE -> spork.<VestingStorage.SporkData>getData().getVestingAddresses().size();
			case LEDGER_BLACKLIST -> spork.<LedgerBlacklist.SporkData>getData().getLegacyAddresses().size();
			case LEGACY_WHITELIST -> spork.<LegacyWhiteList.SporkData>getData().getApprovedLegacyAddresses().size();
			case BOARD_KEYS -> spork.<BoardKeys.SporkData>getData().getChanges().size();
			case STORAGE, LEDGER_FEE, COMMUNICATION, STATISTICS_PUBKEY, UNDEFINED -> null;
		};
	}

	@Provide
	public Arbitrary<Type> definedTypes() {
		return Arbitraries.of(Type.defined());
	}

	@Example
	public void shouldUseDefaultsOnEmptyDatabase() {
		final SporkDatabaseInfo info = new SporkDatabaseInfo();

		assertThat(info.getMintStorageEntries().getLastChanged(), equalTo(SporkDatabaseInfo.LASTCHANGED_NEVER));
		assertThat(info.getMintSupply().getLastChanged(), equalTo(SporkDatabaseInfo.LASTCHANGED_NEVER));
		assertThat(info.getVestingStoragEntries().getLastChanged(), equalTo(SporkDatabaseInfo.LASTCHANGED_NEVER));

		assertThat(info.getStorage(), is(nullValue()));
		assertThat(info.getLedgerBlacklistEntries(), is(nullValue()));
		assertThat(info.getLedgerFee(), is(nullValue()));
		assertThat(info.getCommunication(), is(nullValue()));
		assertThat(info.getLegacyWhiteListEntries(), is(nullValue()));
		assertThat(info.getStatisticsPubKey(), is(nullValue()));
		assertThat(info.getBoardKeyChanges(), is(nullValue()));
	}

	@Property(tries = 200)
	public void shouldShowAnOverviewOnlyOfATypeThisRunTakes(@ForAll("definedTypes") Type type,
		@ForAll boolean preview) {
		run(preview);

		final SporkDatabaseInfo info = new SporkDatabaseInfo(SporkDatabase.builder().build());
		final Overview<?, String> overview = overviewOf(info, type);

		if (SporkRelease.isTaken(type)) {
			assertThat(type.toString(), overview, is(notNullValue()));
			assertThat(type.toString(), overview.getLastChanged(), equalTo(SporkDatabaseInfo.LASTCHANGED_NEVER));
			assertThat(type.toString(), overview.getAmount(), equalTo(noneOf(type)));
		} else {
			assertThat(type.toString(), overview, is(nullValue()));
		}
	}

	@SneakyThrows
	@Property(tries = 200)
	@Domain(SuiteDomain.class)
	public void shouldSetOverviewOnPopulatedDatabase(@ForAll("provideGridSpork") @NotNull GridSpork gridSpork,
		@ForAll boolean preview) {
		run(preview);

		final SporkDatabase sporkDatabase = SporkDatabase.builder().build();
		sporkDatabase.set(gridSpork);

		final SporkDatabaseInfo info = new SporkDatabaseInfo(sporkDatabase);
		final Overview<?, String> overview = overviewOf(info, gridSpork.getType());

		if (SporkRelease.isTaken(gridSpork.getType())) {
			assertThat(overview, is(notNullValue()));
			assertThat(overview.getLastChanged(), equalTo(gridSpork.getTimeStamp().toString()));
			assertThat(overview.getAmount(), equalTo(amountOf(gridSpork)));
		} else {
			assertThat(overview, is(nullValue()));
		}
	}

	@SneakyThrows
	@Property(tries = 50)
	public void shouldLeaveOutAnOverviewOfATypeThisRunDoesNotTake(@ForAll boolean preview) {
		run(preview);

		final SporkDatabase database = SporkDatabase.builder().build();
		Type.defined().forEach(type -> database.set(GridSpork.create(type)));

		final ObjectMapper mapper = new JsonConfiguration().getContext(Object.class);
		final JsonNode shown = mapper.readTree(mapper.writeValueAsString(new SporkDatabaseInfo(database)));

		assertThat(shown.size(), equalTo(SporkRelease.types().size() + 1));

		List.of("storage", "ledgerBlacklistEntries", "ledgerFee", "communication")
			.forEach(name -> assertThat(name, shown.has(name), is(preview)));
	}

	@Example
	public void shouldShowTheAmountOfASporkWithoutATimestamp() {
		final LegacyWhiteList spork = new LegacyWhiteList();

		spork.<LegacyWhiteList.SporkData>getData().getApprovedLegacyAddresses().add("0123456789abcdef");

		final SporkDatabase database = SporkDatabase.builder().build();
		database.set(spork);

		final SporkDatabaseInfo info = new SporkDatabaseInfo(database);

		assertThat(info.getLegacyWhiteListEntries().getAmount(), equalTo(1));
		assertThat(info.getLegacyWhiteListEntries().getLastChanged(),
			equalTo(SporkDatabaseInfo.LASTCHANGED_NEVER));
	}
}
