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
import io.netty.channel.ChannelFuture;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.EncoderException;
import java.util.List;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.unigrid.hedgehog.model.network.Packet;
import org.unigrid.hedgehog.model.network.packet.PublishNodeDetails;
import org.unigrid.hedgehog.model.network.packet.StoreFragment;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

public class FrameHeaderTest {
	private static final int HEADER_SIZE = 8;

	@Property(tries = 50)
	public void statesTheTypeAndTheSizeOfWhatFollows(@ForAll long requestId, @ForAll byte[] fragment) {
		final EmbeddedChannel channel = new EmbeddedChannel(new StoreFragmentEncoder());

		channel.writeOutbound(StoreFragment.builder().requestId(requestId).fragment(fragment).build());

		final ByteBuf frame = channel.readOutbound();

		assertThat(frame.readUnsignedShort(), equalTo(FrameDecoder.MAGIC & 0xffff));
		assertThat(frame.readShort(), equalTo(Packet.Type.STORE_FRAGMENT.getValue()));
		assertThat(frame.readInt(), equalTo(Long.BYTES + Integer.BYTES + fragment.length));
		assertThat(frame.readableBytes(), equalTo(Long.BYTES + Integer.BYTES + fragment.length));
		frame.release();
	}

	/* The first text is written before the second turns out to be too long, so the start of a frame was there */
	@Example
	public void leavesNothingOnTheStreamOfAPacketThatCannotBeWritten() {
		final EmbeddedChannel channel = new EmbeddedChannel(new PublishNodeDetailsEncoder());
		final ChannelFuture refused = channel.writeOneOutbound(PublishNodeDetails.builder().version("0.0.9")
			.protocols(List.of("a".repeat(PublishNodeDetails.MAX_TEXT_LENGTH + 1))).build());

		channel.flushOutbound();
		assertThat(refused.cause(), instanceOf(EncoderException.class));
		assertThat(channel.readOutbound(), nullValue());

		channel.writeOutbound(PublishNodeDetails.builder().version("0.0.9").build());

		final ByteBuf frame = channel.readOutbound();

		assertThat(frame.getInt(HEADER_SIZE - Integer.BYTES), equalTo(frame.readableBytes() - HEADER_SIZE));
		assertThat(channel.readOutbound(), is(nullValue()));
		frame.release();
	}
}
