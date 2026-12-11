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

package org.unigrid.hedgehog.model.network.codec;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler.Sharable;
import io.netty.channel.ChannelHandlerContext;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import org.unigrid.hedgehog.model.network.Packet;
import org.unigrid.hedgehog.model.network.codec.api.PacketEncoder;
import org.unigrid.hedgehog.model.network.packet.PublishNodeDetails;

@Sharable
public class PublishNodeDetailsEncoder extends AbstractMessageToByteEncoder<PublishNodeDetails>
	implements PacketEncoder<PublishNodeDetails> {

	/*
	    Packet format, each text as one byte of length followed by that many bytes of ASCII:
	    0..............................................................63
	    [                << Frame Header (FrameDecoder) >>             ]
	    [  version, of length 0 when not said  ][ number of protocols  ]
	    [                         << protocols >>                      ]
	*/
	@Override
	public Optional<ByteBuf> encode(ChannelHandlerContext ctx, PublishNodeDetails details) throws Exception {
		if (details.getProtocols().size() > PublishNodeDetails.MAX_PROTOCOLS) {
			throw new IllegalArgumentException("Too many protocols: " + details.getProtocols().size());
		}

		final ByteBuf out = Unpooled.buffer();

		write(out, Objects.requireNonNullElse(details.getVersion(), ""));
		out.writeByte(details.getProtocols().size());
		details.getProtocols().forEach(protocol -> write(out, protocol));

		return Optional.of(out);
	}

	private static void write(ByteBuf out, String text) {
		final byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);

		if (bytes.length > PublishNodeDetails.MAX_TEXT_LENGTH) {
			throw new IllegalArgumentException("Text of " + bytes.length + " bytes");
		}

		out.writeByte(bytes.length);
		out.writeBytes(bytes);
	}

	@Override
	public Packet.Type getCodecType() {
		return Packet.Type.PUBLISH_NODE_DETAILS;
	}
}
