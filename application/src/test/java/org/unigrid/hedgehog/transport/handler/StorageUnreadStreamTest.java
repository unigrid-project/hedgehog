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

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import mockit.Mock;
import mockit.MockUp;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.BeforeProperty;
import net.jqwik.api.lifecycle.PropagationMode;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;
import org.unigrid.hedgehog.jqwik.MockitHook;
import org.unigrid.hedgehog.model.cdi.CDIUtil;
import org.unigrid.hedgehog.model.network.packet.DeleteGroup;
import org.unigrid.hedgehog.model.network.packet.FetchFragment;
import org.unigrid.hedgehog.model.network.packet.FragmentStatus.Entry;
import org.unigrid.hedgehog.model.network.packet.HasFragment;
import org.unigrid.hedgehog.model.network.packet.StoreFragment;
import org.unigrid.hedgehog.model.storage.GroupId;
import org.unigrid.hedgehog.model.storage.GroupKey;
import org.unigrid.hedgehog.model.storage.StorageStatus;
import org.unigrid.hedgehog.service.storage.FragmentKeeper;
import org.unigrid.hedgehog.transport.initializer.PeerPipeline;
import org.unigrid.hedgehog.transport.initializer.RegisterQuicChannelInitializer.Type;

/* A peer can ask for a whole fragment in a few bytes, so one that asks and does not read would fill the memory of this
   node with answers. The stream is the node's own pipeline, and only what an example lets the peer read leaves it. */
@AddLifecycleHook(value = MockitHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class StorageUnreadStreamTest {
	private static final int FRAGMENT_BYTES = 64 * 1024;
	private static final int MOST_WAITING_BYTES = 4 * 1024 * 1024;
	private static final int REQUESTS = 1000;
	private static final int SMALL_REQUESTS = 30_000;
	private static final int MOST_WAITING_ANSWERS = 10_000;
	private static final GroupId GROUP = GroupId.of(new byte[GroupId.SIZE]);

	private static int asked;

	private static final class Unread extends EmbeddedChannel {
		private boolean reading;

		private Unread() {
			super(PeerPipeline.handlers(Type.SERVER, false, true).toArray(ChannelHandler[]::new));
		}

		@Override
		protected void doWrite(ChannelOutboundBuffer in) throws Exception {
			if (reading) {
				super.doWrite(in);
			}
		}

		private long pending() {
			return unsafe().outboundBuffer().totalPendingWriteBytes();
		}

		private long bytesRead() {
			long bytes = 0;

			reading = true;
			flush();

			for (ByteBuf next = readOutbound(); next != null; next = readOutbound()) {
				bytes += next.readableBytes();
				next.release();
			}

			reading = false;
			return bytes;
		}
	}

	@BeforeProperty
	private void keepAFragment() {
		asked = 0;

		new MockUp<FragmentKeeper>() {
			@Mock public Optional<byte[]> fetch(GroupId groupId) {
				asked++;
				return Optional.of(new byte[FRAGMENT_BYTES]);
			}

			@Mock public StorageStatus store(byte[] encoded) {
				asked++;
				return StorageStatus.OK;
			}

			@Mock public List<Entry> census(List<GroupId> groupIds) {
				asked++;
				return List.of();
			}

			@Mock public StorageStatus delete(GroupId groupId, byte[] publicKey, long timestamp, byte[] signature) {
				asked++;
				return StorageStatus.OK;
			}
		};

		new MockUp<CDIUtil>() {
			@Mock @SuppressWarnings({ "unchecked", "rawtypes" })
			void resolveAndRun(Class<?> type, Consumer consumer) {
				if (type == FragmentKeeper.class) {
					consumer.accept(new FragmentKeeper(null, null, null));
				}
			}
		};
	}

	private static void fetch(Unread stream, int times) {
		IntStream.range(0, times).forEach(id -> stream.pipeline().fireChannelRead(FetchFragment.builder().requestId(id)
			.groupId(GROUP).build()));
	}

	@Example
	public void holdsNoMoreForAPeerThatDoesNotReadThanTheLimitAndOneAnswer() {
		final Unread stream = new Unread();

		fetch(stream, REQUESTS);

		assertThat(stream.pending(), greaterThan((long) FRAGMENT_BYTES));
		assertThat(stream.pending(), lessThan((long) MOST_WAITING_BYTES + 2 * FRAGMENT_BYTES));
		assertThat(stream.isOpen(), is(true));
	}

	/* An answer of a few bytes costs far more to hold than those bytes, so answers count by more than their size */
	@Example
	public void holdsFewSmallAnswersForAPeerThatDoesNotRead() {
		final Unread stream = new Unread();

		IntStream.range(0, SMALL_REQUESTS).forEach(id -> stream.pipeline().fireChannelRead(StoreFragment.builder()
			.requestId(id).fragment(new byte[1]).build()));

		assertThat(stream.unsafe().outboundBuffer().size(), greaterThan(1));
		assertThat(stream.unsafe().outboundBuffer().size(), lessThan(MOST_WAITING_ANSWERS));
	}

	/* No request is worked on whose answer would be held back, and it is taken again once the peer has read */
	@Example
	public void asksTheKeeperNothingForAPeerThatDoesNotRead() {
		final Unread stream = new Unread();

		fetch(stream, REQUESTS);

		final int before = asked;

		stream.pipeline().fireChannelRead(StoreFragment.builder().requestId(1).fragment(new byte[1]).build());
		stream.pipeline().fireChannelRead(HasFragment.builder().requestId(2).groupIds(List.of(GROUP)).build());
		stream.pipeline().fireChannelRead(DeleteGroup.builder().requestId(3).groupId(GROUP)
			.publicKey(new byte[GroupKey.PUBLIC_KEY_SIZE]).signature(new byte[GroupKey.SIGNATURE_SIZE]).build());
		assertThat(asked, equalTo(before));

		stream.bytesRead();
		fetch(stream, 1);
		assertThat(asked, equalTo(before + 1));
	}

	/* A stream takes no more after a fragment or so, yet a peer that fetches many at once gets them all */
	@Property(tries = 10)
	public void answersEveryRequestOfAPeerThatFetchesManyAtOnce(@ForAll @IntRange(min = 1, max = 60) int fetches) {
		final Unread stream = new Unread();

		fetch(stream, fetches);
		assertThat(stream.bytesRead(), greaterThan((long) fetches * FRAGMENT_BYTES));
	}
}
