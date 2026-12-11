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
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.unigrid.hedgehog.model.network.Packet;
import org.unigrid.hedgehog.model.network.codec.api.PacketDecoder;
import org.unigrid.hedgehog.model.network.packet.PublishNodeDetails;

public class PublishNodeDetailsDecoder extends AbstractReplayingDecoder<PublishNodeDetails>
	implements PacketDecoder<PublishNodeDetails> {

	/* The format is described by PublishNodeDetailsEncoder */
	@Override
	public Optional<PublishNodeDetails> typedDecode(ChannelHandlerContext ctx, ByteBuf in) throws Exception {
		final String version = read(in);
		final int count = in.readUnsignedByte();

		if (count > PublishNodeDetails.MAX_PROTOCOLS) {
			throw new CorruptedFrameException("A node names " + count + " protocols");
		}

		final List<String> protocols = new ArrayList<>(count);

		for (int i = 0; i < count; i++) {
			protocols.add(read(in));
		}

		final PublishNodeDetails details = new PublishNodeDetails();

		details.setVersion(version.isEmpty() ? null : version);
		details.setProtocols(List.copyOf(protocols));
		return Optional.of(details);
	}

	/* Printable ASCII only, as what a peer says is shown on the terminal of whoever lists the nodes */
	private static String read(ByteBuf in) {
		final int length = in.readUnsignedByte();

		if (length > PublishNodeDetails.MAX_TEXT_LENGTH) {
			throw new CorruptedFrameException("A node detail of " + length + " bytes");
		}

		final byte[] bytes = new byte[length];

		in.readBytes(bytes);

		for (byte b : bytes) {
			if (b < ' ' || b > '~') {
				throw new CorruptedFrameException("A node detail that is not printable");
			}
		}

		return new String(bytes, StandardCharsets.US_ASCII);
	}

	@Override
	public Packet.Type getCodecType() {
		return Packet.Type.PUBLISH_NODE_DETAILS;
	}
}
