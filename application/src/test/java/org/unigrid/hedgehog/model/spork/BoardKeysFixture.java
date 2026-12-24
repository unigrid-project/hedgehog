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

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.SneakyThrows;
import mockit.Mock;
import mockit.MockUp;
import net.jqwik.api.lifecycle.AfterTry;
import net.jqwik.api.lifecycle.BeforeTry;
import org.unigrid.hedgehog.model.Network;
import org.unigrid.hedgehog.model.crypto.CheckMeter;
import org.unigrid.hedgehog.model.crypto.NetworkKey;
import org.unigrid.hedgehog.model.crypto.Signature;

/* Board keys for the tests: a pool of keys in the order of their public keys, of which the release builds in those a
   test names, and changes to them approved by the keys a test names */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class BoardKeysFixture {
	public static final List<Signature> KEYS = keys(8);

	private static volatile String[] builtIn;
	private static final AtomicReference<Instant> LAST_STAMP = new AtomicReference<>(Instant.EPOCH);

	@SneakyThrows
	private static List<Signature> keys(int count) {
		final List<Signature> keys = new ArrayList<>();

		for (int i = 0; i < count; i++) {
			keys.add(new Signature());
		}

		keys.sort(Comparator.comparing(Signature::getPublicKey));
		return List.copyOf(keys);
	}

	/* A time stamp for a version, later than every one that this method gave before and never behind the clock, so that
	   versions made in a row follow on each other however quickly they are made */
	public static Instant nextStamp() {
		return LAST_STAMP.updateAndGet(last -> {
			final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
			return now.isAfter(last) ? now : last.plusMillis(1);
		});
	}

	public static Signature key(int index) {
		return KEYS.get(index);
	}

	public static List<Signature> keys(int... indices) {
		return Arrays.stream(indices).mapToObj(KEYS::get).toList();
	}

	public static String[] publicKeysOf(Collection<Signature> keys) {
		return keys.stream().map(Signature::getPublicKey).sorted().toArray(String[]::new);
	}

	/* The keys that NetworkKey answers as built into the release, for as long as the test runs */
	public static void buildIn(List<Signature> keys) {
		builtIn = publicKeysOf(keys);

		/* The fake is made only where it is not in place, as making one takes longer than most tests that need it */
		if (NetworkKey.getBuiltInKeys() != builtIn) {
			new MockUp<NetworkKey>() {
				@Mock public String[] getBuiltInKeys() {
					return builtIn;
				}
			};
		}
	}

	/* A release that ships the chain given, read as the release reads its resource, and that builds in the keys that
	   the node goes by now, or other keys, as a network of keys of its own does */
	public static void shipping(List<KeyChange> chain, boolean isBuiltIn) {
		BoardKeyChain.setRelease(BoardKeyChain.Release.read(new ByteArrayInputStream(BoardKeyChain.encoded(chain)),
			isBuiltIn ? Set.copyOf(Arrays.asList(NetworkKey.getBuiltInKeys())) : Set.of()));
	}

	/* The release as it is, which a class that stands in another one in a test goes back to before every other one */
	public static void asReleased() {
		BoardKeyChain.setRelease(null);
	}

	public static byte[] rootOf(List<Signature> builtIn) {
		return BoardKeyChain.root(Network.BOARD_KEYS_EPOCH, List.of(publicKeysOf(builtIn)));
	}

	/* The next change of the chain, to the keys given and approved by the approvers given, made now */
	public static KeyChange change(byte[] root, List<KeyChange> before, Collection<Signature> active,
		Collection<Signature> approvers) {

		final KeyChange change = new KeyChange(before.size(), Instant.now().truncatedTo(ChronoUnit.MILLIS),
			BoardKeyChain.headOf(root, before), new ArrayList<>(List.of(publicKeysOf(active))), new ArrayList<>());

		approve(change, approvers);
		return change;
	}

	@SneakyThrows
	public static void approve(KeyChange change, Collection<Signature> approvers) {
		for (Signature approver : approvers.stream().sorted(Comparator.comparing(Signature::getPublicKey)).toList()) {
			change.getApprovals().add(new KeyChange.Approval(approver.getPublicKey(),
				approver.signInOneForm(change.getSignable())));
		}

		change.getApprovals().sort(Comparator.comparing(KeyChange.Approval::getKey));
	}

	public static BoardKeys.SporkData chainOf(KeyChange... changes) {
		final BoardKeys.SporkData data = new BoardKeys.SporkData();

		data.getChanges().addAll(List.of(changes));
		return data;
	}

	/* A first version of the spork with this chain, signed by the two keys given */
	@SneakyThrows
	public static BoardKeys signed(BoardKeys.SporkData chain, Signature signer, Signature cosigner) {
		final BoardKeys spork = (BoardKeys) GridSpork.firstVersionOf(withChain(chain));

		spork.setTimeStamp(nextStamp());
		spork.sign(signer.getPrivateKey());
		spork.cosign(cosigner.getPrivateKey());
		return spork;
	}

	/* A first version of the spork with this chain, signed by the two keys given whether or not the chain holds or
	   makes them active, as anyone who holds them can */
	@SneakyThrows
	public static BoardKeys signedAnyway(BoardKeys.SporkData chain, Signature signer, Signature cosigner) {
		final BoardKeys spork = (BoardKeys) GridSpork.firstVersionOf(withChain(chain));

		spork.setTimeStamp(nextStamp());
		spork.sign(signer.getPrivateKey());
		spork.setCosignature(cosigner.signInOneForm(spork.getSignable()));
		return spork;
	}

	private static BoardKeys withChain(BoardKeys.SporkData chain) {
		final BoardKeys spork = new BoardKeys();

		spork.setTimeStamp(Instant.now().minusSeconds(1));
		spork.setData(chain);
		return spork;
	}

	/* The longest chain there can be: the board adds key 2 to keys 0 and 1 and switches it off again, in turn */
	public static List<KeyChange> longestChain() {
		final byte[] root = rootOf(keys(0, 1));
		final List<KeyChange> chain = new ArrayList<>();

		while (chain.size() < BoardKeyChain.MAX_CHANGES) {
			chain.add(chain.size() % 2 == 0 ? change(root, chain, keys(0, 1, 2), keys(0, 1, 2))
				: change(root, chain, keys(0, 1), keys(0, 1)));
		}

		return chain;
	}

	/* A key made here, which is then the only one that the node trusts */
	@SneakyThrows
	public static Signature trustedKey() {
		final Signature signature = new Signature();

		new MockUp<NetworkKey>() {
			@Mock public String[] getPublicKeys() {
				return new String[] { signature.getPublicKey() };
			}
		};

		return signature;
	}

	/* How many checks of a signature the work asks for */
	public static int checksOf(BooleanSupplier work) {
		final AtomicInteger checks = new AtomicInteger();

		CheckMeter.charging(() -> checks.incrementAndGet() > 0, work::getAsBoolean);
		return checks.get();
	}

	/* A test after which the node goes by the keys of the release again */
	public interface KeysPutBack {
		@AfterTry
		default void putTheKeysBack() {
			NetworkKey.reset();
		}
	}

	/* A test of a release that builds in keys 0 and 1 */
	public interface TwoKeysBuiltIn extends KeysPutBack {
		@BeforeTry
		default void buildInTwoKeys() {
			buildIn(keys(0, 1));
		}
	}
}
