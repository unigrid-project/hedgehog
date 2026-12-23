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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import lombok.SneakyThrows;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.lifecycle.BeforeContainer;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import org.unigrid.hedgehog.model.option.NetOptions;
import org.unigrid.hedgehog.server.BaseServerTest;
import org.unigrid.hedgehog.server.TestServer;

public class P2PClientTest extends BaseServerTest {
	private static final int FAILED_CONNECTS = 5;

	@BeforeContainer
	private static void closeQuickly() {
		QuickShutdown.fake();
	}

	/* Each on a thread of its own, as every client waits for its event loop to end. One that fails to close fails the
	   test when it is joined. */
	private static void closeTogether(List<P2PClient> clients) {
		clients.stream().map(client -> CompletableFuture.runAsync(client::close, Thread.ofPlatform()::start)).toList()
			.forEach(CompletableFuture::join);
	}

	@SneakyThrows
	@Property(tries = 5)
	public void shouldRemoveThreadsAfterClose(@ForAll("provideTestServers") List<TestServer> servers) {
		final double originalNumberOfThreads = Thread.activeCount();

		final List<P2PClient> clients = new ArrayList<>();

		for (TestServer server : servers) {
			clients.add(new P2PClient(server.getP2p().getHostName(), server.getP2p().getPort()));
		}

		closeTogether(clients);

		await().until(() -> (double) Thread.activeCount(), is(closeTo(originalNumberOfThreads, 2.0)));
	}

	@Example
	public void shouldRemoveThreadsAfterFailedConnect() {
		final double originalNumberOfThreads = Thread.activeCount();

		for (int i = 0; i < FAILED_CONNECTS; i++) {
			try {
				new P2PClient("no-such-host.invalid", NetOptions.DEFAULT_PORT);
				assertThat("Unexpected connection", false);
			} catch (Exception ex) {
				/* Expected, the host does not resolve */
			}
		}

		await().until(() -> (double) Thread.activeCount(), is(closeTo(originalNumberOfThreads, 2.0)));
	}
}
