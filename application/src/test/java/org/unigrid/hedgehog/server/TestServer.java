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

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.file.Path;
import java.util.Optional;
import lombok.Getter;
import me.alexpanov.net.FreePortFinder;
import mockit.Expectations;
import org.unigrid.hedgehog.model.option.NetOptions;
import org.unigrid.hedgehog.model.option.RestOptions;
import org.unigrid.hedgehog.model.option.SocksOptions;
import org.unigrid.hedgehog.model.Network;
import org.unigrid.hedgehog.model.cdi.CDIUtil;
import org.unigrid.hedgehog.model.network.ConnectionLimiter;
import org.unigrid.hedgehog.server.p2p.P2PServer;
import org.unigrid.hedgehog.server.rest.RestServer;
import org.unigrid.hedgehog.server.socks.SocksServer;

@ApplicationScoped
public class TestServer {
	/* A GeoIP database that is not there, on one file system in memory that every server of the tests shares */
	private static final Path GEOIP = Jimfs.newFileSystem(Configuration.unix()).getPath("/data/geoip/country.mmdb");

	@Inject @Getter
	private P2PServer p2p;

	@Inject @Getter
	private RestServer rest;

	@Inject @Getter
	private SocksServer socks;

	/* A server of the tests has no seeds: the mocked NetOptions.isSeeds() gives false, so Network.getSeeds() gives none */
	public static void mockProperties(TestServer server) {
		mockPeerProperties(server);
		mockRestProperties(server);
	}

	/* The server that the other nodes talk to and nothing else, as starting the one for commands costs a class of many
	   servers more than everything it tests */
	public static void mockPeerProperties(TestServer server) {
		mockNetOptions();
		CDIUtil.instantiate(server.getP2p());
	}

	public static void mockRestProperties(TestServer server) {
		mockRestOptions();
		CDIUtil.instantiate(server.getRest());
	}

	/* Only for tests that mock SocksOptions, as BaseServerTest does: an unmocked option would be stale static state.
	   The GeoIP database is a file that is not there, as the mocked path would hand the reader a mocked stream. */
	public static void mockSocksProperties(TestServer server) {
		new Expectations() {{
			SocksOptions.getHost(); result = "localhost";
			SocksOptions.getPort(); result = FreePortFinder.findFreeLocalPort();
			SocksOptions.getCountry(); result = Optional.empty(); minTimes = 0;
			SocksOptions.getGeoip(); result = GEOIP; minTimes = 0;
		}};

		CDIUtil.instantiate(server.getSocks());
	}

	/* Only for tests that mock Network. Where it is not mocked, recording Network.getSeeds() runs it and so records the
	   NetOptions.isSeeds() it calls, which then hands out the seeds where a boolean is expected. */
	public static void mockProperties() {
		mockNetOptions();
		mockRestOptions();

		new Expectations() {{
			Network.getSeeds(); result = new String[] { "127.0.200.1", "127.0.200.2", "127.0.200.3" };
		}};
	}

	private static void mockNetOptions() {
		new Expectations() {{
			/* Each call moves the finder on. Asking for the port after the last one would leave it to be handed to
			   the next caller as well, and a host that lets a port be bound twice, once to an address and once to
			   every address, calls it free. */
			NetOptions.getHost(); result = "localhost";
			NetOptions.getPort(); result = FreePortFinder.findFreeLocalPort();
			NetOptions.getMaxInbound(); result = ConnectionLimiter.MAX_IN_ALL; minTimes = 0;
		}};
	}

	private static void mockRestOptions() {
		new Expectations() {{
			RestOptions.getHost(); result = "localhost";
			RestOptions.getPort(); result = FreePortFinder.findFreeLocalPort();
		}};
	}
}
