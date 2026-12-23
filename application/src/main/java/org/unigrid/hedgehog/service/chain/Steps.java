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

package org.unigrid.hedgehog.service.chain;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class Steps {
	/* Runs every step, whatever an earlier one throws, and throws the first failure with the later ones on it. So the
	   chains after one whose listener fails still get their entries passed on, and a failing drain does not hide the
	   failure of the offers before it. */
	static void runAll(final List<Runnable> steps) {
		Throwable first = null;

		for (final Runnable step : steps) {
			try {
				step.run();
			} catch (RuntimeException | Error ex) {
				if (first == null) {
					first = ex;
				} else {
					suppress(first, ex);
				}
			}
		}

		if (first instanceof RuntimeException failure) {
			throw failure;
		}

		if (first instanceof Error failure) {
			throw failure;
		}
	}

	/* A preallocated exception can be thrown by two steps, and a throwable cannot suppress itself */
	private static void suppress(final Throwable into, final Throwable failure) {
		if (into != failure) {
			into.addSuppressed(failure);
		}
	}
}
