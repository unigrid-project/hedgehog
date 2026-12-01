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

package org.unigrid.hedgehog.model.bootstrap;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.bouncycastle.crypto.digests.KeccakDigest;

/* An address as an EVM wallet writes it: 0x and forty hexadecimal digits. The ledger holds no such account, so a mint
   to one is a promise that a node counts and answers for, but that the ledger does not make. The mint spork holds it
   in lower case only, which leaves one spelling per address. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class EvmText {
	private static final String PREFIX = "0x";
	private static final Pattern STORED = Pattern.compile("0x[0-9a-f]{40}");
	private static final Pattern TYPED = Pattern.compile("0x[0-9a-fA-F]{40}");
	private static final int DIGEST_BITS = 256;
	private static final int NIBBLE_BITS = 4;
	private static final int NIBBLE_MASK = 0x0f;
	private static final int FIRST_UPPER_CASE_NIBBLE = 8;

	public static boolean isStored(final String text) {
		return Objects.nonNull(text) && STORED.matcher(text).matches();
	}

	/* Whether a person meant an EVM address, whatever the case of its digits says about it */
	public static boolean isShaped(final String text) {
		return Objects.nonNull(text) && TYPED.matcher(text).matches();
	}

	/* The stored spelling of an address as a person types it. Digits whose letters are all of one case carry no check.
	   Mixed case is the checksum of EIP-55, and an address that does not hold it was mistyped. */
	public static Optional<String> typed(final String text) {
		if (!isShaped(text)) {
			return Optional.empty();
		}

		final String digits = text.substring(PREFIX.length());
		final String lowerCase = digits.toLowerCase(Locale.ROOT);
		final boolean isOfOneCase = digits.equals(lowerCase) || digits.equals(digits.toUpperCase(Locale.ROOT));

		return isOfOneCase || digits.equals(checksummed(lowerCase)) ? Optional.of(PREFIX + lowerCase)
			: Optional.empty();
	}

	/* Whether an address carries the checksum of EIP-55, which one typed in a single case mostly does not */
	public static boolean isChecksummed(final String text) {
		if (!isShaped(text)) {
			return false;
		}

		final String digits = text.substring(PREFIX.length());

		return digits.equals(checksummed(digits.toLowerCase(Locale.ROOT)));
	}

	/* A letter is upper case where the same place of the Keccak-256 hash of the lower-case digits is 8 or more */
	private static String checksummed(final String digits) {
		final KeccakDigest keccak = new KeccakDigest(DIGEST_BITS);
		final byte[] text = digits.getBytes(StandardCharsets.US_ASCII);
		final byte[] hash = new byte[keccak.getDigestSize()];

		keccak.update(text, 0, text.length);
		keccak.doFinal(hash, 0);

		final StringBuilder checksummed = new StringBuilder(digits);

		for (int place = 0; place < checksummed.length(); place++) {
			final int shift = place % 2 == 0 ? NIBBLE_BITS : 0;

			if (((hash[place / 2] >> shift) & NIBBLE_MASK) >= FIRST_UPPER_CASE_NIBBLE) {
				checksummed.setCharAt(place, Character.toUpperCase(checksummed.charAt(place)));
			}
		}

		return checksummed.toString();
	}
}
