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

import io.netty.channel.ChannelHandler.Sharable;
import io.netty.channel.ChannelHandlerContext;
import org.unigrid.hedgehog.model.network.Node;
import org.unigrid.hedgehog.model.network.packet.PublishNodeDetails;

/* What a node says about itself is kept on the stream it said it on, so it goes when the stream does, and it is
   there whether or not the topology holds the node yet */
@Sharable
public class PublishNodeDetailsChannelHandler extends AbstractInboundHandler<PublishNodeDetails> {
	public PublishNodeDetailsChannelHandler() {
		super(PublishNodeDetails.class);
	}

	@Override
	public void typedChannelRead(ChannelHandlerContext ctx, PublishNodeDetails details) throws Exception {
		ctx.channel().attr(Node.Details.KEY).set(Node.Details.builder()
			.version(details.getVersion())
			.protocols(details.getProtocols().toArray(String[]::new))
			.build());
	}
}
