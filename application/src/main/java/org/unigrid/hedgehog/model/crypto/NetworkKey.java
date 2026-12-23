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

package org.unigrid.hedgehog.model.crypto;

import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.security.spec.InvalidKeySpecException;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.unigrid.hedgehog.model.option.NetOptions;

@Slf4j
public class NetworkKey {
	private static final int CHALLENGE_SIZE = 32;

	/* What the chain of the board keys spork that this node holds makes of the board keys. The options are read for as
	   long as nothing is installed, so a network started with keys of its own goes by them until its board changes
	   them. */
	private static final AtomicReference<ActiveKeys> INSTALLED = new AtomicReference<>();

	/* Counts every change of what is installed, so that what is judged by the keys can be kept until they change */
	private static final AtomicLong GENERATION = new AtomicLong();

	/* The board keys of the release, or of a private network that gives its own, which the chain of changes to the
	   board keys is rooted in */
	public static String[] getBuiltInKeys() {
		return NetOptions.getNetworkKeys();
	}

	/* One read, so that a decision over two signatures is made against one set of keys */
	public static ActiveKeys getActiveKeys() {
		return Objects.requireNonNullElseGet(INSTALLED.get(), () -> ActiveKeys.of(Arrays.asList(getBuiltInKeys())));
	}

	public static String[] getPublicKeys() {
		return getActiveKeys().active().toArray(String[]::new);
	}

	/* The keys a signature log may name: every key that was ever active, as a version that a key signed before it was
	   switched off is history that stays readable. A log only grows under a head that two active keys signed, so a key
	   that was switched off adds nothing to one. */
	public static Set<String> getLogKeys() {
		final ActiveKeys installed = INSTALLED.get();

		return Objects.isNull(installed) ? new LinkedHashSet<>(Arrays.asList(getPublicKeys())) : installed.known();
	}

	/**
	* Goes by the keys of a chain from now on when it is longer than the one installed, and says whether it is. A chain
	* that a node holds only grows, so a chain no longer than the installed one is one the node has moved past, or a
	* fork of it that came later.
	*/
	public static boolean install(ActiveKeys keys) {
		final ActiveKeys before = INSTALLED.get();
		final boolean isInstalled = INSTALLED.updateAndGet(installed -> keys.length() > lengthOf(installed) ? keys
			: installed) == keys;

		if (isInstalled && before != keys) {
			GENERATION.incrementAndGet();
		}

		return isInstalled;
	}

	public static long getGeneration() {
		return GENERATION.get();
	}

	private static int lengthOf(ActiveKeys installed) {
		return Objects.isNull(installed) ? 0 : installed.length();
	}

	/* A process that starts over goes by the built-in keys again and has checked no signature, as each test of a
	   process does */
	public static void reset() {
		INSTALLED.set(null);
		GENERATION.incrementAndGet();
		VerifiedSignatures.forget();
	}

	public static Optional<String> signerOf(Signable signable) {
		return signerOf(DigestUtils.sha512(signable.getSignable()), signable.getSignature());
	}

	public static Optional<String> signerOf(byte[] digest, byte[] signature) {
		return signerOf(digest, signature, Arrays.asList(getPublicKeys()));
	}

	/* A signature that verified before names its signer for nothing, before any key is tried that did not make it */
	public static Optional<String> signerOf(byte[] digest, byte[] signature, Collection<String> keys) {
		return keys.stream().filter(key -> VerifiedSignatures.isKnown(key, digest, signature)).findFirst()
			.or(() -> keys.stream().filter(key -> verifies(digest, signature, key)).findFirst());
	}

	private static boolean verifies(byte[] digest, byte[] signature, String key) {
		try {
			return Signature.verifyDigest(digest, signature, key);
		} catch (VerifySignatureException ex) {
			traced(ex);
			return false;
		}
	}

	/* A signature that a peer sent can fail every key, and the text and the stack of each failure are for a node that
	   logs at trace level, so they are built only for one */
	private static void traced(VerifySignatureException ex) {
		log.atTrace().setMessage("{}:{}").addArgument(ex::getMessage)
			.addArgument(() -> ExceptionUtils.getStackTrace(ex)).log();
	}

	public static boolean isTrusted(String privateKey) {
		return isOneOf(privateKey, Arrays.asList(getPublicKeys()));
	}

	/* Whether the private key is that of one of the public keys given, which is told by a signature over random data */
	public static boolean isOneOf(String privateKey, Collection<String> publicKeys) {
		final byte[] data = RandomUtils.nextBytes(CHALLENGE_SIZE);

		try {
			final byte[] signature = new Signature(Optional.of(privateKey), Optional.empty()).sign(data);

			return signerOf(DigestUtils.sha512(data), signature, publicKeys).isPresent();
		} catch (InvalidAlgorithmParameterException | IllegalArgumentException | InvalidKeySpecException
			| NoSuchAlgorithmException | SigningException ex) {

			/* What failed can quote the private key, so only the kind of the failure is logged */
			log.atTrace().log("Failed to sign with the private key: {}", ex.getClass().getSimpleName());
			return false;
		}
	}
}
