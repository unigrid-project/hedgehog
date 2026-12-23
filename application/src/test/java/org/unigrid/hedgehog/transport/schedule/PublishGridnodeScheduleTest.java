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

package org.unigrid.hedgehog.transport.schedule;

import jakarta.inject.Inject;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import lombok.SneakyThrows;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.unigrid.hedgehog.jqwik.ArbitraryGenerator;
import org.unigrid.hedgehog.model.crypto.Signature;
import org.unigrid.hedgehog.model.gridnode.Gridnode;
import org.unigrid.hedgehog.model.gridnode.GridnodeFixtures;
import org.unigrid.hedgehog.model.network.Node;
import org.unigrid.hedgehog.model.network.Topology;
import org.unigrid.hedgehog.model.network.packet.PublishGridnode;
import org.unigrid.hedgehog.server.TestServer;

public class PublishGridnodeScheduleTest extends BaseScheduleTest<PublishGridnodeSchedule, PublishGridnode, Void> {
	public static final int PERIOD_MS = 250;
	public static final int ROUNDS = 12;

	@Inject
	private Topology topology;


	public PublishGridnodeScheduleTest() {
		super(PERIOD_MS, TimeUnit.MILLISECONDS, PublishGridnodeSchedule.class);
	}

	private enum Family {
		IP4, IP6
	}

	@SneakyThrows
	public void provideActiveGridnode(@ForAll Family family,
		@ForAll @IntRange(min = 1024, max = 65535) int port) {

		String address = switch (family) {
			case IP4 -> ArbitraryGenerator.ip4();
			case IP6 -> ArbitraryGenerator.ip6();
		};

		Node node;

		if (port % 3 == 0) {
			node = Node.fromAddress((family == Family.IP4 ? "%s" : "[%s]").formatted(address));
		} else {
			node = Node.fromAddress((family == Family.IP4 ? "%s:%d" : "[%s]:%d").formatted(address, port));
		}
		topology.addNode(node);
		topology.offerGridnode(GridnodeFixtures.signed(new Signature(), Gridnode.Status.ACTIVE,
			node.getAddress().getHostString(), System.currentTimeMillis()
		));
	}

	@Property(tries = 3)
	public void shoulBeAbleToPropagateNetwork(@ForAll("provideTestServers") List<TestServer> servers) throws Exception {
		for (int i = 0; i < 8; i++) {
			provideActiveGridnode(Family.IP4, new Random().nextInt(1024, 65535));
		}

		schedulesEveryClient(servers, ROUNDS);
	}
}
