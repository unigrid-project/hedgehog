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

package org.unigrid.hedgehog.model.network;

import io.netty.channel.Channel;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.unigrid.hedgehog.model.gridnode.Gridnode;

/* The streams this node holds to a gridnode: those of the link of the topology node at the gridnode's address, the
   main stream and the one chain traffic has to itself. A gridnode that announces a name has none until the name is
   looked up, which holds up no caller. */
@RequiredArgsConstructor
public class GridnodeChannels {
	private final Supplier<Set<Node>> nodes;
	private final AnnouncedNodes announced = new AnnouncedNodes();

	public Optional<Channel> of(final Gridnode target) {
		return connectionOf(target).map(Connection::getChannel);
	}

	/* A closed chain stream is not handed out again: the peer has none for chain traffic until it connects anew */
	public Optional<Channel> chainOf(final Gridnode target) {
		return activeChain(connectionOf(target));
	}

	private static Optional<Channel> activeChain(final Optional<Connection> connection) {
		return connection.flatMap(Connection::getChainChannel).filter(Channel::isActive);
	}

	/* As of(), but a name that was never looked up before has its answer by the time this completes, or none within the
	   time that a request is given */
	public CompletableFuture<Optional<Channel>> find(final Gridnode target) {
		return findConnection(target).thenApply(connection -> connection.map(Connection::getChannel));
	}

	/* What find() is to of(), for chainOf() */
	public CompletableFuture<Optional<Channel>> findChain(final Gridnode target) {
		return findConnection(target).thenApply(GridnodeChannels::activeChain);
	}

	private Optional<Connection> connectionOf(final Gridnode target) {
		return Optional.ofNullable(target.getHostName()).flatMap(announced::at).flatMap(this::connectionTo);
	}

	private CompletableFuture<Optional<Connection>> findConnection(final Gridnode target) {
		return Optional.ofNullable(target.getHostName()).map(announced::find)
			.orElseGet(() -> CompletableFuture.completedFuture(Optional.empty()))
			.thenApply(wanted -> wanted.flatMap(this::connectionTo));
	}

	private Optional<Connection> connectionTo(final Node wanted) {
		return nodes.get().stream().filter(GridnodeChannels::isResolved).filter(wanted::equals).findFirst()
			.flatMap(GridnodeChannels::linkOf);
	}

	/* Node.equals compares resolved addresses and throws on a node without one; the topology set is shared with
	   other threads, so one malformed element must not make the whole lookup fail */
	private static boolean isResolved(final Node node) {
		return node != null && node.getAddress() != null && !node.getAddress().isUnresolved();
	}

	/* A lookup runs per packet: a node made by hand that holds no link, or a connection without a stream, means no
	   stream, not a failure */
	private static Optional<Connection> linkOf(final Node node) {
		return isMalformed(node.getConnection()) || isMalformed(node.getInbound()) ? Optional.empty() : node.link();
	}

	private static boolean isMalformed(final Optional<Connection> link) {
		return link == null || link.filter(held -> held.getChannel() == null).isPresent();
	}
}
