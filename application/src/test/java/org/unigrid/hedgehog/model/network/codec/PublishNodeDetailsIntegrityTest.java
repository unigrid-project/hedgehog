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

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import lombok.SneakyThrows;
import mockit.Mocked;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import org.apache.commons.lang3.mutable.MutableInt;
import org.apache.commons.lang3.tuple.Pair;
import static com.shazam.shazamcrest.matcher.Matchers.sameBeanAs;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.unigrid.hedgehog.jqwik.Expect.assertThrows;
import org.unigrid.hedgehog.model.network.Packet;
import org.unigrid.hedgehog.model.network.packet.PublishNodeDetails;

public class PublishNodeDetailsIntegrityTest extends BaseCodecTest<PublishNodeDetails> {
	@Provide
	public Arbitrary<PublishNodeDetails> provideDetails() {
		final Arbitrary<String> text = Arbitraries.strings().withCharRange('!', '~').ofMinLength(1)
			.ofMaxLength(PublishNodeDetails.MAX_TEXT_LENGTH);

		return Combinators.combine(text.injectNull(0.2),
			text.list().ofMaxSize(PublishNodeDetails.MAX_PROTOCOLS)).as((version, protocols) -> {

				final PublishNodeDetails details = PublishNodeDetails.builder().version(version)
					.protocols(protocols).build();

				details.setType(Packet.Type.PUBLISH_NODE_DETAILS);
				return details;
			});
	}

	@Property(tries = 100)
	@SneakyThrows
	public void shouldMatch(@ForAll("provideDetails") PublishNodeDetails details,
		@Mocked ChannelHandlerContext context) {

		final Optional<Pair<MutableInt, MutableInt>> sizes = getSizeHolder();
		final PublishNodeDetails result = encodeDecode(details, new PublishNodeDetailsEncoder(),
			new PublishNodeDetailsDecoder(), context, sizes);

		assertThat(result, sameBeanAs(details));
		assertThat(result, equalTo(details));
		assertThat(sizes.get().getLeft(), equalTo(sizes.get().getRight()));
	}

	/* What a peer says ends up on the terminal of whoever lists the nodes */
	@Example
	public void shouldRefuseTextThatIsNotPrintable(@Mocked ChannelHandlerContext context) {
		final byte[] escape = "\u001b[2J".getBytes(StandardCharsets.US_ASCII);

		assertThrows(CorruptedFrameException.class, () -> new PublishNodeDetailsDecoder().typedDecode(context,
			Unpooled.buffer().writeByte(escape.length).writeBytes(escape).writeByte(0)));
	}

	@Example
	public void shouldRefuseMoreProtocolsThanAnyNodeOffers(@Mocked ChannelHandlerContext context) {
		assertThrows(CorruptedFrameException.class, () -> new PublishNodeDetailsDecoder().typedDecode(context,
			Unpooled.buffer().writeByte(0).writeByte(PublishNodeDetails.MAX_PROTOCOLS + 1)));
	}

	@Example
	public void shouldNotEncodeMoreThanADecoderTakes(@Mocked ChannelHandlerContext context) {
		final PublishNodeDetails details = PublishNodeDetails.builder()
			.protocols(List.of("a".repeat(PublishNodeDetails.MAX_TEXT_LENGTH + 1))).build();

		assertThrows(IllegalArgumentException.class,
			() -> new PublishNodeDetailsEncoder().encode(context, details));
	}
}
