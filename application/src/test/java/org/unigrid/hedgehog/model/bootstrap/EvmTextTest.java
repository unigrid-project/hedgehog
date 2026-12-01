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

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;

/* An EVM address as a person types it and as the mint spork stores it: 0x and forty hex digits, stored in one lower-case
   spelling, while a typed spelling of one case carries no check and a mixed one has to hold the EIP-55 checksum */
public class EvmTextTest {
	private static final int DIGITS = 40;
	private static final String PREFIX = "0x";
	private static final String STORED = PREFIX + "5aaeb6053f3e94c9b9a09f33669435e7ef1beaed";
	private static final String UPPER = PREFIX + "5AAEB6053F3E94C9B9A09F33669435E7EF1BEAED";
	private static final List<String> CHECKSUMMED = List.of(
		"0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed",
		"0xfB6916095ca1df60bB79Ce92cE3Ea74c37c5d359",
		"0xdbF03B407c01E7cD3CBea99509d93f8DDDC8C6FB",
		"0xD1220A0cf47c7B9Be7A2E6BA89F429762e7b9aDb"
	);

	@Provide
	public Arbitrary<String> storedAddresses() {
		return Arbitraries.strings().withChars("0123456789abcdef").ofLength(DIGITS).map(digits -> PREFIX + digits);
	}

	/* With a letter, so that the upper-case spelling differs from the lower-case one */
	@Provide
	public Arbitrary<String> letteredAddresses() {
		return Arbitraries.strings().withChars("0123456789abcdef").ofLength(DIGITS - 1)
			.map(digits -> PREFIX + "a" + digits);
	}

	private static String withDigits(String address, String digits) {
		return address.substring(0, PREFIX.length()) + digits;
	}

	private static String flipped(String address, int place) {
		final char letter = address.charAt(place);

		return address.substring(0, place) + (Character.isUpperCase(letter) ? Character.toLowerCase(letter)
			: Character.toUpperCase(letter)) + address.substring(place + 1);
	}

	@Property
	public void keepsAnAddressOfLowerCaseDigitsAsItIsStored(@ForAll("storedAddresses") String address) {
		assertThat(EvmText.isStored(address), is(true));
		assertThat(EvmText.isShaped(address), is(true));
		assertThat(EvmText.typed(address), equalTo(Optional.of(address)));
	}

	@Property
	public void holdsNoAddressOfUpperCaseDigitsAsStored(@ForAll("letteredAddresses") String address) {
		final String upper = withDigits(address, address.substring(PREFIX.length()).toUpperCase(Locale.ROOT));

		assertThat(EvmText.isStored(upper), is(false));
		assertThat(EvmText.isShaped(upper), is(true));
		assertThat(EvmText.typed(upper), equalTo(Optional.of(address)));
	}

	@Example
	public void keepsTheStoredSpellingOfAChecksummedAddressOfMixedCase() {
		for (String address : CHECKSUMMED) {
			assertThat(address, EvmText.isStored(address), is(false));
			assertThat(address, EvmText.isShaped(address), is(true));
			assertThat(address, EvmText.isChecksummed(address), is(true));
			assertThat(address, EvmText.typed(address), equalTo(Optional.of(address.toLowerCase(Locale.ROOT))));
		}
	}

	/* A spelling of one case carries no check, so a mistyped character in it goes unnoticed */
	@Example
	public void holdsNoChecksumOfAnAddressInASingleCase() {
		assertThat(EvmText.isChecksummed(STORED), is(false));
		assertThat(EvmText.isChecksummed(UPPER), is(false));
	}

	@Example
	public void refusesAChecksummedAddressWhenOneLetterIsFlipped() {
		for (String address : CHECKSUMMED) {
			for (int place = PREFIX.length(); place < address.length(); place++) {
				if (Character.isLetter(address.charAt(place))) {
					final String misCased = flipped(address, place);

					assertThat(misCased, EvmText.isShaped(misCased), is(true));
					assertThat(misCased, EvmText.isChecksummed(misCased), is(false));
					assertThat(misCased, EvmText.typed(misCased), equalTo(Optional.empty()));
				}
			}
		}
	}

	@Example
	public void refusesWhatIsNoEvmAddress() {
		for (String text : List.of("", " ", PREFIX, PREFIX + "a".repeat(DIGITS - 1),
			PREFIX + "a".repeat(DIGITS + 1), "0X" + "a".repeat(DIGITS), PREFIX + "g".repeat(DIGITS),
			" " + PREFIX + "a".repeat(DIGITS), PREFIX + "a".repeat(DIGITS) + " ")) {

			assertThat(text, EvmText.isStored(text), is(false));
			assertThat(text, EvmText.isShaped(text), is(false));
			assertThat(text, EvmText.isChecksummed(text), is(false));
			assertThat(text, EvmText.typed(text), equalTo(Optional.empty()));
		}

		assertThat(EvmText.isStored(null), is(false));
		assertThat(EvmText.isShaped(null), is(false));
		assertThat(EvmText.isChecksummed(null), is(false));
		assertThat(EvmText.typed(null), equalTo(Optional.empty()));
	}
}
