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

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.incubator.codec.quic.QuicStreamChannel;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Optional;
import net.jqwik.api.Example;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.PropagationMode;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.arrayContaining;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import org.unigrid.hedgehog.common.model.Version;
import org.unigrid.hedgehog.jqwik.RestoreOptionsHook;
import org.unigrid.hedgehog.model.Network;
import org.unigrid.hedgehog.model.network.packet.AskNodeDetails;
import org.unigrid.hedgehog.model.network.packet.PublishNodeDetails;
import org.unigrid.hedgehog.model.option.OptionsCli;
import org.unigrid.hedgehog.transport.handler.AskNodeDetailsChannelHandler;
import org.unigrid.hedgehog.transport.handler.PublishNodeDetailsChannelHandler;

@AddLifecycleHook(value = RestoreOptionsHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class NodeDetailsTest {
	private static final InetSocketAddress ADDRESS = new InetSocketAddress("127.0.0.1", 1234);

	@Example
	public void shouldAnswerWithItsVersionAndProtocols() {
		OptionsCli.parse(List.of("daemon"));

		final EmbeddedChannel channel = new EmbeddedChannel(new AskNodeDetailsChannelHandler());

		channel.writeInbound(AskNodeDetails.builder().build());

		final PublishNodeDetails answer = channel.readOutbound();

		assertThat(answer.getVersion(), is(Version.getVersionNumber()));
		assertThat(answer.getProtocols(), is(List.of(Network.getProtocols())));
	}

	@Example
	public void shouldAnswerOnlyWithWhatWasAsked() {
		OptionsCli.parse(List.of("daemon"));

		final EmbeddedChannel channel = new EmbeddedChannel(new AskNodeDetailsChannelHandler());

		channel.writeInbound(AskNodeDetails.builder().version(false).protocol(false).build());

		final PublishNodeDetails answer = channel.readOutbound();

		assertThat(answer.getVersion(), is(nullValue()));
		assertThat(answer.getProtocols(), is(List.of()));
	}

	@Example
	public void shouldListWhatTheNodeSaidOnTheStreamItDialed() throws InterruptedException {
		try (QuicLoopback loopback = QuicLoopback.between(new String[] { Network.SPORK_PROTOCOL },
			new String[] { Network.SPORK_PROTOCOL })) {

			final QuicStreamChannel stream = loopback.stream();

			stream.pipeline().addLast(new PublishNodeDetailsChannelHandler());
			stream.pipeline().fireChannelRead(PublishNodeDetails.builder().version("1.2.3")
				.protocols(List.of("hedgehog/1.2.3", "gridspork/1.2.3")).build());

			final Node node = Node.builder().address(ADDRESS)
				.connection(Optional.of(ConnectionContainer.builder().channel(stream).build())).build();

			org.awaitility.Awaitility.await().until(() -> "1.2.3".equals(node.getDetails().getVersion()));

			assertThat(node.getDetails().getProtocols(),
				arrayContaining("hedgehog/1.2.3", "gridspork/1.2.3"));
		}
	}

	/* A node of release 0.0.9 or earlier does not answer, so all that is known of it is what the handshake said */
	@Example
	public void shouldListTheAgreedProtocolOfANodeThatSaidNothing() throws InterruptedException {
		try (QuicLoopback loopback = QuicLoopback.between(QuicLoopback.PREVIOUS_RELEASE,
			QuicLoopback.PREVIOUS_RELEASE)) {

			final Node node = Node.builder().address(ADDRESS)
				.connection(Optional.of(ConnectionContainer.builder().channel(loopback.stream()).build()))
				.build();

			assertThat(node.getDetails().getProtocols(), arrayContaining(QuicLoopback.PREVIOUS_RELEASE[0]));
			assertThat(node.getDetails().getVersion(), is(nullValue()));
		}
	}

	@Example
	public void shouldListNoDetailsOfANodeThatIsNotConnected() {
		final Node node = Node.builder().address(ADDRESS).build();

		assertThat(node.getDetails().getProtocols(), is(nullValue()));
		assertThat(node.getDetails().getVersion(), is(nullValue()));
	}
}
