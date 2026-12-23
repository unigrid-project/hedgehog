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

package org.unigrid.hedgehog.transport.schedule;

import io.netty.channel.Channel;
import org.unigrid.hedgehog.transport.handler.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import lombok.Getter;
import lombok.Setter;
import mockit.Invocation;
import mockit.Mock;
import mockit.MockUp;
import net.jqwik.api.lifecycle.AfterProperty;
import net.jqwik.api.lifecycle.BeforeContainer;
import net.jqwik.api.lifecycle.BeforeProperty;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import org.unigrid.hedgehog.client.p2p.P2PClient;
import org.unigrid.hedgehog.client.p2p.QuickShutdown;
import org.unigrid.hedgehog.jqwik.MockOn;
import org.unigrid.hedgehog.model.network.Packet;
import org.unigrid.hedgehog.server.TestServer;
import org.unigrid.hedgehog.transport.initializer.RegisterQuicChannelInitializer;

public class BaseScheduleTest<S extends Schedulable, T extends Packet, H> extends BaseHandlerTest<T, H> {
	private static final Duration PATIENCE = Duration.ofSeconds(30);

	@Getter @Setter private volatile Optional<Consumer<Channel>> scheduleCallback = Optional.empty();
	private final Class<S> scheduleType;
	private final int period;
	private TimeUnit timeUnit;

	public BaseScheduleTest(int period, TimeUnit timeUnit, Class<S> scheduleType) {
		this(period, timeUnit, scheduleType, (Class<H>) Void.class);
	}

	public BaseScheduleTest(int period, TimeUnit timeUnit, Class<S> scheduleType, Class<H> channelType) {
		super(channelType);
		this.scheduleType = scheduleType;
		this.period = period;
		this.timeUnit = timeUnit;
	}

	@BeforeContainer
	private static void closeQuickly() {
		QuickShutdown.fake();
	}

	@BeforeProperty
	private void mockBefore() {
		new MockUp<AbstractSchedule>() {
			@Mock public int getPeriod(Invocation invocation) {
				return MockOn.instance(scheduleType, invocation, period);
			}

			@Mock public TimeUnit getTimeUnit(Invocation invocation) {
				return MockOn.instance(scheduleType, invocation, timeUnit);
			}

			@Mock public boolean executeOnCreation(Invocation invocation) {
				return MockOn.instance(scheduleType, invocation, false);
			}
		};

		new MockUp<S>() {
			@Mock public Consumer<Channel> getConsumer(Invocation invocation) {
				final Consumer<Channel> originalConsumer = invocation.proceed();

				return channel -> {
					originalConsumer.accept(channel);
					
					scheduleCallback.ifPresent(callback -> callback.accept(channel));
				};
			}
		};
	}

	/* Connects a client to each server and waits until they were scheduled so many times each, taken together */
	protected void schedulesEveryClient(List<TestServer> servers, int rounds) throws Exception {
		final AtomicInteger invocations = new AtomicInteger();
		final List<P2PClient> clients = new ArrayList<>();

		try {
			for (TestServer server : servers) {
				clients.add(new P2PClient(server.getP2p().getHostName(), server.getP2p().getPort()));
			}

			final long start = System.nanoTime();

			setScheduleCallback(Optional.of(channel -> {
				/* Only count scheduling in one direction */
				if (RegisterQuicChannelInitializer.Type.CLIENT.is(channel)) {
					invocations.incrementAndGet();
				}
			}));

			await().atMost(PATIENCE).failFast("A connection closed while the runs were counted",
				() -> clients.stream().anyMatch(client -> !client.getChannel().isActive()))
				.untilAtomic(invocations, greaterThanOrEqualTo(rounds * servers.size()));

			final long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

			/* Half, because the fixed-rate schedule can make up a run delayed by a busy machine right after the count
			   starts */
			assertThat(elapsedMillis, greaterThanOrEqualTo(timeUnit.toMillis(period) * rounds / 2));
		} finally {
			close(clients);
		}
	}

	/* Together, as each client waits for its event loop to end, and without waiting on its stream, whose shutdown fails
	   once it died with its connection and would hide why the property failed */
	protected void close(List<P2PClient> clients) {
		clients.forEach(P2PClient::closeDirty);
		clients.forEach(client -> client.getGroup().ifPresent(group -> group.terminationFuture()
			.awaitUninterruptibly(PATIENCE.toMillis())));
		setScheduleCallback(Optional.empty());
	}

	@AfterProperty
	private void clearCallback() {
		scheduleCallback = Optional.empty();
	}
}
