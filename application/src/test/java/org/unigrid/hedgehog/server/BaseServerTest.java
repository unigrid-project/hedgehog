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

package org.unigrid.hedgehog.server;

import jakarta.enterprise.inject.spi.CDI;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import mockit.Delegate;
import mockit.Expectations;
import mockit.Mocked;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.ForAll;
import net.jqwik.api.Provide;
import net.jqwik.api.lifecycle.BeforeContainer;
import net.jqwik.api.lifecycle.BeforeTry;
import org.jboss.weld.environment.se.WeldContainer;
import org.unigrid.hedgehog.model.option.LedgerOptions;
import org.unigrid.hedgehog.model.option.NetOptions;
import org.unigrid.hedgehog.model.option.PreviewMockUp;
import org.unigrid.hedgehog.model.option.RestOptions;
import org.unigrid.hedgehog.model.option.SocksOptions;
import org.unigrid.hedgehog.jqwik.BaseMockedWeldTest;
import org.unigrid.hedgehog.jqwik.Instances;
import org.unigrid.hedgehog.jqwik.NamedCDIProvider;
import org.unigrid.hedgehog.jqwik.WeldSetup;

@WeldSetup(TestServer.class)
public class BaseServerTest extends BaseMockedWeldTest {
	private static final int NUM_SERVERS = 20;

	@Mocked
	protected NetOptions netOptions;

	@Mocked
	protected RestOptions restOptions;

	@Mocked
	protected LedgerOptions ledgerOptions;

	@Mocked
	protected SocksOptions socksOptions;

	@Inject @Instances(NUM_SERVERS)
	private List<TestServer> servers;

	@Provide
	public Arbitrary<List<TestServer>> provideTestServers(@ForAll @IntRange(min = 0, max = NUM_SERVERS - 1) int from,
		@ForAll @IntRange(min = 1, max = NUM_SERVERS) int num) {

		return Arbitraries.shuffle(servers.subList(from, Math.min(from + num, NUM_SERVERS)));
	}

	protected List<TestServer> servers() {
		return servers;
	}

	protected String containerName(int index) {
		return getClass().getSimpleName() + (index + 1);
	}

	/* Most tests read the state a server wrote through the shared CDI.current(), so isolating the servers is opt-in */
	protected boolean isolateContainers() {
		return false;
	}

	/* A server offers the ledger protocol and carries its pipeline only when the node runs a ledger */
	protected boolean runsLedger() {
		return false;
	}

	/* Whether the servers answer commands too, which only a class that sends them any asks for */
	protected boolean runsRest() {
		return false;
	}

	/* Faked rather than recorded each try: the threads of the servers read the switch whenever they take, send or act
	   on a spork, and a read from one of them while a try records its expectations can take the recorded answer */
	@BeforeContainer
	private static void turnThePreviewOn() {
		new PreviewMockUp();
	}

	@BeforeTry
	public void before() {
		new Expectations() {{
			LedgerOptions.isLedger(); result = runsLedger(); minTimes = 0;
		}};

		for (int i = 0; i < servers.size(); i++) {
			final TestServer server = servers.get(i);

			if (isolateContainers()) {
				NamedCDIProvider.within(containerName(i), () -> TestServer.mockProperties(server, runsRest()));
			} else {
				TestServer.mockProperties(server, runsRest());
			}
		}
	}

	/* Only for tests that isolate their containers: each reads the port of its own server from the one NetOptions */
	protected final void recordAPortForEachContainer() {
		final Map<String, Integer> ports = new HashMap<>();

		for (int i = 0; i < servers().size(); i++) {
			ports.put(containerName(i), servers().get(i).getP2p().getPort());
		}

		new Expectations() {{
			NetOptions.getPort(); minTimes = 0;
			result = new Delegate<Integer>() {
				int port() {
					return ports.get(((WeldContainer) CDI.current()).getId());
				}
			};
		}};
	}
}
