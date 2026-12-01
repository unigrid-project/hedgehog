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
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.Validate;
import org.unigrid.hedgehog.model.Address;
import org.unigrid.hedgehog.model.bootstrap.EvmText;
import org.unigrid.hedgehog.model.bootstrap.LedgerText;
import org.unigrid.hedgehog.model.bootstrap.MintEntry;
import org.unigrid.hedgehog.model.spork.BoardKeyChain;
import org.unigrid.hedgehog.model.spork.BoardKeys;
import org.unigrid.hedgehog.model.spork.ChunkData;
import org.unigrid.hedgehog.model.spork.CommunicationSpork;
import org.unigrid.hedgehog.model.spork.GridSpork;
import org.unigrid.hedgehog.model.spork.GridSpork.Type;
import org.unigrid.hedgehog.model.spork.LedgerBlacklist;
import org.unigrid.hedgehog.model.spork.LedgerFee;
import org.unigrid.hedgehog.model.spork.LegacyWhiteList;
import org.unigrid.hedgehog.model.spork.MintStorage;
import org.unigrid.hedgehog.model.spork.MintStorage.SporkData.Location;
import org.unigrid.hedgehog.model.spork.MintSupply;
import org.unigrid.hedgehog.model.spork.SporkAmount;
import org.unigrid.hedgehog.model.spork.StatisticsPubKey;
import org.unigrid.hedgehog.model.spork.StorageSpork;
import org.unigrid.hedgehog.model.spork.VestingStorage;
import org.unigrid.hedgehog.model.spork.VestingStorage.SporkData.Vesting;

/* What a spork may hold beyond what its wire form bounds, by its type. The command line checks a spork by these rules
   before it signs it, and a node checks one that is handed to it over REST before it holds it or sends it on, so a
   change that no node can act on is refused when it is made, not found out by every node when it is due. A spork
   from a peer is not judged again: two board keys signed it, and a node of a later release with stricter rules would
   otherwise refuse what the network carries. Of a spork with entries, only the entries that the new version adds or
   changes are judged: those of the stored version were taken when it was made, under the rules of that time, and
   are no part of the change. The answer is an IllegalArgumentException that says what is wrong. The mints are
   judged as the ledger reads them, which the snapshot model knows, so the rules sit above both the sporks and that
   model. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SporkContent {
	private static final String AMOUNT_BOUNDS = "at most " + SporkAmount.MAX_DECIMALS + " decimals and "
		+ SporkAmount.MAX_INTEGER_DIGITS + " digits before the point";

	/* A switch over every type outgrows the complexity limit of a method, so each type lists its check here */
	private static final Map<Type, BiConsumer<ChunkData, ChunkData>> CHECKS = Map.of(
		Type.MINT_STORAGE, SporkContent::mintStorage,
		Type.MINT_SUPPLY, (data, stored) -> mintSupply((MintSupply.SporkData) data),
		Type.VESTING_STORAGE, SporkContent::vestingStorage,
		Type.STORAGE, (data, stored) -> ((StorageSpork.SporkData) data).validate(),
		Type.LEDGER_BLACKLIST, (data, stored) -> ((LedgerBlacklist.SporkData) data).validate(),
		Type.LEDGER_FEE, (data, stored) -> ((LedgerFee.SporkData) data).validate(),
		Type.COMMUNICATION, (data, stored) -> ((CommunicationSpork.SporkData) data).validate(),
		Type.LEGACY_WHITELIST, (data, stored) -> ((LegacyWhiteList.SporkData) data).validate(),
		Type.STATISTICS_PUBKEY, (data, stored) -> statisticsKey((StatisticsPubKey.SporkData) data),
		Type.BOARD_KEYS, (data, stored) -> BoardKeyChain.verify(((BoardKeys.SporkData) data).getChanges())
	);

	private static final Pattern HEX = Pattern.compile("\\p{XDigit}+");

	public static void validate(GridSpork spork, GridSpork stored) {
		Validate.isTrue(Objects.nonNull(spork.getData()), "A spork of type %s holds no data", spork.getType());
		CHECKS.getOrDefault(spork.getType(), SporkContent::unchecked).accept(spork.getData(),
			Objects.isNull(stored) ? null : stored.getData());
	}

	/* A type with no rules of its own */
	private static void unchecked(ChunkData data, ChunkData stored) {
		/* Empty on purpose */
	}

	/* The key is shown to whoever signs it, so it is no text that could hide a character from them */
	private static void statisticsKey(StatisticsPubKey.SporkData data) {
		Validate.isTrue(Objects.nonNull(data.getPublicKey()) && HEX.matcher(data.getPublicKey()).matches(),
			"The public key of the statistics is hexadecimal digits and nothing else");
	}

	/* The entries that are new to the stored data or differ from what it holds */
	private static <K, V, D> Stream<Map.Entry<K, V>> changed(Map<K, V> entries, D stored, Function<D, Map<K, V>> of) {
		final Map<K, V> before = Objects.isNull(stored) ? Map.of() : of.apply(stored);

		return entries.entrySet().stream()
			.filter(entry -> !Objects.equals(entry.getValue(), before.get(entry.getKey())));
	}

	private static void mintStorage(ChunkData data, ChunkData stored) {
		final MintStorage.SporkData mints = (MintStorage.SporkData) data;

		mints.validate();
		changed(mints.getMints(), (MintStorage.SporkData) stored, MintStorage.SporkData::getMints)
			.filter(mint -> !isCancellation(mint, (MintStorage.SporkData) stored))
			.forEach(mint -> requireMintable(mint.getKey(), mint.getValue()));
	}

	/* An amount of nothing on an entry that the stored spork holds voids that mint, which is the one way to take a
	   wrong one back, as no version drops an entry */
	private static boolean isCancellation(Map.Entry<Location, BigDecimal> mint, MintStorage.SporkData stored) {
		return Objects.nonNull(mint.getValue()) && mint.getValue().signum() == 0
			&& SporkAmount.isWithinBounds(mint.getValue()) && Objects.nonNull(stored)
			&& stored.getMints().containsKey(mint.getKey());
	}

	/* The amount is judged first, by the bounds of the wire: an exponent could write out as gigabytes */
	private static void requireMintable(Location location, BigDecimal amount) {
		final String wif = Objects.isNull(location.getAddress()) ? null : location.getAddress().getWif();
		final String mint = "The mint of " + wif + " at " + Integer.toUnsignedString(location.getHeight()) + ": ";

		Validate.isTrue(Objects.nonNull(amount) && SporkAmount.isWithinBounds(amount), "%san amount has %s", mint,
			AMOUNT_BOUNDS);

		Validate.isTrue(EvmText.isStored(wif) || Optional.ofNullable(wif).flatMap(LedgerText::address).isPresent(),
			"%sthe address is neither an old-style Unigrid address, a ledger account of 64 lower-case "
				+ "hexadecimal characters nor 0x and 40 lower-case hexadecimal characters", mint);

		try {
			MintEntry.heightOf(wif, Integer.toUnsignedLong(location.getHeight()));
		} catch (IllegalArgumentException ex) {
			throw new IllegalArgumentException(mint + ex.getMessage(), ex);
		}

		Validate.isTrue(MintEntry.countedUnits(amount).isPresent(), "%sthe amount is below one unit (0.00000001) "
			+ "or above what the ledger counts (92233720368.54775807)", mint);
	}

	private static void mintSupply(MintSupply.SporkData data) {
		final BigDecimal maxSupply = data.getMaxSupply();

		Validate.isTrue(Objects.nonNull(maxSupply) && maxSupply.signum() >= 0
			&& SporkAmount.isWithinBounds(maxSupply), "A maximum supply is not negative and has %s",
			AMOUNT_BOUNDS);
	}

	private static void vestingStorage(ChunkData data, ChunkData stored) {
		final VestingStorage.SporkData vestings = (VestingStorage.SporkData) data;

		vestings.validate();
		changed(vestings.getVestingAddresses(), (VestingStorage.SporkData) stored,
			VestingStorage.SporkData::getVestingAddresses).forEach(entry -> requireVestable(entry.getKey(),
			entry.getValue()));
	}

	/* The start and the duration have no empty form on the wire, so a vesting without them cannot be signed. What vests
	   to an address that no ledger knows vests to no one, and such an address can hide a character from whoever signs
	   it, so the address is one that a mint could go to. */
	private static void requireVestable(Address address, Vesting vesting) {
		final String of = "The vesting of " + address.getWif() + " ";

		Validate.isTrue(Optional.ofNullable(address.getWif()).flatMap(LedgerText::address).isPresent(), "%sis to an"
			+ " address that is neither an old-style Unigrid address nor a ledger account of 64 lower-case"
			+ " hexadecimal characters", of);
		Validate.isTrue(Objects.nonNull(vesting.getAmount()) && SporkAmount.isWithinBounds(vesting.getAmount()),
			"%shas an amount of %s", of, AMOUNT_BOUNDS);
		Validate.isTrue(Objects.nonNull(vesting.getStart()), "%shas a start", of);
		Validate.isTrue(Objects.nonNull(vesting.getDuration()), "%shas a duration", of);
	}
}
