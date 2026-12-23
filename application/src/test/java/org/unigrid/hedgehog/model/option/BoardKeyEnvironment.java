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

package org.unigrid.hedgehog.model.option;

import mockit.Mock;
import mockit.MockUp;

/* The environment of the node for a test, where the one of whoever runs the tests may hold a board key */
public final class BoardKeyEnvironment {
	private static final String PROBE = "a key that tells whether the fake is in place";

	private static volatile String key;

	static {
		/* JMockit calls the fakes reflectively, but a test run only opens the packages of the tests it selects */
		BoardKeyEnvironment.class.getModule().addOpens(BoardKeyEnvironment.class.getPackageName(),
			MockUp.class.getModule());
	}

	/* The fake is made only where it is not in place, as making one takes longer than most tests that need it */
	public static void holds(String given) {
		key = PROBE;

		if (!PROBE.equals(BoardKeyOptions.environmentKey())) {
			new MockUp<BoardKeyOptions>() {
				@Mock String environmentKey() {
					return key;
				}
			};
		}

		key = given;
	}

	public static void isEmpty() {
		holds(null);
	}
}
