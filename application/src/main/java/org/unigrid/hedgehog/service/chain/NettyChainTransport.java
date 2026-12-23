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

import io.netty.channel.Channel;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.unigrid.hedgehog.model.gridnode.Gridnode;
import org.unigrid.hedgehog.model.network.GridnodeChannels;
import org.unigrid.hedgehog.model.network.Node;

public class NettyChainTransport implements ChainTransport {
	private final GridnodeChannels channels;
	private final Supplier<Collection<Gridnode>> gridnodes;

	public NettyChainTransport(final Supplier<Set<Node>> nodes, final Supplier<Collection<Gridnode>> gridnodes) {
		this.channels = new GridnodeChannels(nodes);
		this.gridnodes = gridnodes;
	}

	@Override
	public Optional<Channel> streamTo(final String gridnodeId) {
		return gridnode(gridnodeId).flatMap(channels::chainOf);
	}

	@Override
	public Optional<Channel> awaitStreamTo(final String gridnodeId) {
		return gridnode(gridnodeId).flatMap(gridnode -> channels.findChain(gridnode).join());
	}

	private Optional<Gridnode> gridnode(final String id) {
		return gridnodes.get().stream().filter(gridnode -> id.equals(gridnode.getId())).findFirst();
	}
}
