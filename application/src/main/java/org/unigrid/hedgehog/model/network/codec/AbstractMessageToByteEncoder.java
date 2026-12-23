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
import io.netty.handler.codec.MessageToByteEncoder;
import org.unigrid.hedgehog.model.network.codec.api.PacketEncoder;
import org.unigrid.hedgehog.model.network.Packet;

public abstract class AbstractMessageToByteEncoder<T> extends MessageToByteEncoder<T> implements PacketEncoder<T> {
	/* Writes what the packet holds, which follows the header of the frame */
	public abstract void encode(T packet, ByteBuf out) throws Exception;

	/* The packet is written straight into the frame, and the size of it into the header once it is known. A packet
	   that cannot be written leaves nothing on the stream, as the buffer is dropped with the exception. */
	@Override
	public final void encode(ChannelHandlerContext ctx, T packet, ByteBuf out) throws Exception {
		out.writeShort(FrameDecoder.MAGIC);
		out.writeShort(getCodecType().getValue());

		final int size = out.writerIndex();
		out.writeInt(0);

		final int body = out.writerIndex();
		encode(packet, out);
		out.setInt(size, out.writerIndex() - body);
	}

	@Override public abstract Packet.Type getCodecType();
}
