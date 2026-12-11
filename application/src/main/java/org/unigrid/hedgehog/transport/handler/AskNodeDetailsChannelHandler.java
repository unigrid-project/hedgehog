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
import java.util.List;
import org.unigrid.hedgehog.common.model.Version;
import org.unigrid.hedgehog.model.Network;
import org.unigrid.hedgehog.model.network.packet.AskNodeDetails;
import org.unigrid.hedgehog.model.network.packet.PublishNodeDetails;

@Sharable
public class AskNodeDetailsChannelHandler extends AbstractInboundHandler<AskNodeDetails> {
	public AskNodeDetailsChannelHandler() {
		super(AskNodeDetails.class);
	}

	/* Answered only while the stream takes more, as a ping is */
	@Override
	public void typedChannelRead(ChannelHandlerContext ctx, AskNodeDetails ask) throws Exception {
		if (!ctx.channel().isWritable()) {
			return;
		}

		final PublishNodeDetails answer = new PublishNodeDetails();

		if (ask.isVersion()) {
			answer.setVersion(Version.getVersionNumber());
		}

		if (ask.isProtocol()) {
			answer.setProtocols(List.of(Network.getProtocols()));
		}

		ctx.writeAndFlush(answer).addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
	}
}
