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

package org.unigrid.hedgehog.client.p2p;

import io.netty.util.concurrent.AbstractEventExecutorGroup;
import io.netty.util.concurrent.EventExecutorGroup;
import io.netty.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import mockit.Invocation;
import mockit.Mock;
import mockit.MockUp;

public final class QuickShutdown {
	private static final int TIMEOUT_SECONDS = 15;

	static {
		/* JMockit calls the fakes reflectively, but a test run only opens the packages of the tests it selects */
		QuickShutdown.class.getModule().addOpens(QuickShutdown.class.getPackageName(), MockUp.class.getModule());
	}

	/* An event loop that shuts down waits two seconds for more tasks first, and a test that waits for each of its
	   clients to stop waits as long for every one. For tests of clients only: a server sends its peers the last packets
	   meanwhile. */
	public static void fake() {
		new MockUp<AbstractEventExecutorGroup>() {
			@Mock public Future<?> shutdownGracefully(Invocation invocation) {
				return invocation.<EventExecutorGroup>getInvokedInstance().shutdownGracefully(0, TIMEOUT_SECONDS,
					TimeUnit.SECONDS);
			}
		};
	}
}
