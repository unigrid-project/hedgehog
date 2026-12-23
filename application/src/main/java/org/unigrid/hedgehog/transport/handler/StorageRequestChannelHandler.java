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

package org.unigrid.hedgehog.transport.handler;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler.Sharable;
import io.netty.channel.ChannelHandlerContext;
import java.util.function.BiFunction;
import org.unigrid.hedgehog.model.cdi.CDIUtil;
import org.unigrid.hedgehog.model.network.Packet;
import org.unigrid.hedgehog.service.storage.FragmentKeeper;

/* A few bytes ask for a whole fragment, so a peer that asks and does not read could fill the memory of this node with
   answers. Its requests are passed over while this much waits for it, and it asks another gridnode as its own wait for
   the answer ends. That the stream takes no more is no reason to: it takes a single fragment or so, and a peer that
   does read fetches many at once. */
@Sharable
public class StorageRequestChannelHandler<T extends Packet> extends AbstractInboundHandler<T> {
	private static final int MOST_HELD_BYTES = 4 * 1024 * 1024;

	private final BiFunction<FragmentKeeper, T, ? extends Packet> answer;

	public StorageRequestChannelHandler(Class<T> requestType,
		BiFunction<FragmentKeeper, T, ? extends Packet> answer) {

		super(requestType);
		this.answer = answer;
	}

	@Override
	public void typedChannelRead(ChannelHandlerContext ctx, T request) {
		if (PeerActivityHandler.heldFor(ctx.channel()) < MOST_HELD_BYTES) {
			CDIUtil.resolveAndRun(FragmentKeeper.class, keeper -> {
				ctx.writeAndFlush(answer.apply(keeper, request))
					.addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
			});
		}
	}
}
