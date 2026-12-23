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
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.DecoderException;
import java.util.Optional;
import org.unigrid.hedgehog.model.network.codec.api.PacketDecoder;
import org.unigrid.hedgehog.model.network.Packet;

/* Reads the packets of one type. The frame decoder hands on whole frames only, one at a time, so a packet is read at
   once, and a frame of another type goes on to the next decoder untouched. */
public abstract class AbstractPacketDecoder<T extends Packet> extends ChannelInboundHandlerAdapter
	implements PacketDecoder<T> {

	@Override
	public void channelRead(ChannelHandlerContext ctx, Object message) {
		if (message instanceof ByteBuf frame && ctx.channel().attr(Packet.KEY).get() == getCodecType()) {
			take(ctx, frame).ifPresent(ctx::fireChannelRead);
		} else {
			ctx.fireChannelRead(message);
		}
	}

	/* Whatever a frame does wrong is told as a DecoderException, by which a stream knows that its peer is at fault */
	private Optional<T> take(ChannelHandlerContext ctx, ByteBuf frame) {
		try {
			return decode(ctx, frame);
		} catch (DecoderException ex) {
			throw ex;
		} catch (IndexOutOfBoundsException ex) {
			throw new CorruptedFrameException("A frame ends before its packet does", ex);
		} catch (Exception ex) {
			throw new DecoderException(ex);
		} finally {
			frame.release();
		}
	}

	/* A frame holds one packet, no more and no less. A packet that the decoder leaves alone is left whole. */
	@Override
	public Optional<T> decode(ChannelHandlerContext ctx, ByteBuf in) throws Exception {
		final Optional<T> packet = typedDecode(ctx, in);

		if (packet.isPresent() && in.isReadable()) {
			throw new CorruptedFrameException(in.readableBytes() + " bytes follow the packet in its frame");
		}

		return packet;
	}

	public abstract Optional<T> typedDecode(ChannelHandlerContext ctx, ByteBuf in) throws Exception;
}
