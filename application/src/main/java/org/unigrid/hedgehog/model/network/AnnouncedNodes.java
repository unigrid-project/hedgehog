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

import io.netty.util.concurrent.DefaultThreadFactory;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.unigrid.hedgehog.model.geo.HostLiteral;

/* The nodes at the addresses that gridnodes announce. Whoever announces an address chooses it, and the lookup of a name
   takes as long as its name server likes, so a name is looked up on a thread kept for that and is no node until the
   answer is there. The answer is kept for a while, and stays in use while the name is looked up again. A name that took
   long is left alone for many times as long, so that slow names cannot keep the threads from the others. */
final class AnnouncedNodes {
	static final Duration KEPT = Duration.ofMinutes(1);
	static final int REST_FACTOR = 30;
	static final int MAX_NAMES = Topology.MAX_GRIDNODES;
	private static final int LOOKUP_THREADS = 16;
	private static final int LOOKUP_IDLE_SECONDS = 10;

	private final Map<String, Answer> answers = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(final Map.Entry<String, Answer> eldest) {
			return size() > MAX_NAMES;
		}
	};

	private final Executor lookups;
	private final LongSupplier nanoClock;
	private final Function<String, Optional<Node>> resolver;

	private static final class Answer {
		private Optional<Node> node = Optional.empty();
		private final CompletableFuture<Optional<Node>> first = new CompletableFuture<>();
		private boolean awaited;
		private boolean known;
		private long staleAt;
	}

	AnnouncedNodes() {
		this(threads(), System::nanoTime, AnnouncedNodes::resolved);
	}

	AnnouncedNodes(final Executor lookups, final LongSupplier nanoClock,
		final Function<String, Optional<Node>> resolver) {

		this.lookups = lookups;
		this.nanoClock = nanoClock;
		this.resolver = resolver;
	}

	/* No thread starts before there is a name to look up, and none stays without one */
	private static Executor threads() {
		final ThreadPoolExecutor threads = new ThreadPoolExecutor(LOOKUP_THREADS, LOOKUP_THREADS,
			LOOKUP_IDLE_SECONDS, TimeUnit.SECONDS, new ArrayBlockingQueue<>(MAX_NAMES),
			new DefaultThreadFactory("gridnode-lookup", true));

		threads.allowCoreThreadTimeOut(true);
		return threads;
	}

	Optional<Node> at(final String address) {
		return HostLiteral.of(address).isPresent() ? resolver.apply(address) : lookedUp(address);
	}

	/* As at(), but a name without an answer completes this once it has its first one, or as no node when that takes
	   longer than a request may */
	CompletableFuture<Optional<Node>> find(final String address) {
		return HostLiteral.of(address).isPresent() ? CompletableFuture.completedFuture(resolver.apply(address))
			: firstAnswer(address);
	}

	private synchronized CompletableFuture<Optional<Node>> firstAnswer(final String address) {
		final Answer answer = answerFor(address);

		return answer.known || !answer.awaited ? CompletableFuture.completedFuture(answer.node)
			: answer.first.copy().completeOnTimeout(Optional.empty(), PendingRequests.TIMEOUT.toSeconds(),
				TimeUnit.SECONDS);
	}

	private synchronized Optional<Node> lookedUp(final String address) {
		return answerFor(address).node;
	}

	private Answer answerFor(final String address) {
		final Answer answer = answers.computeIfAbsent(address, name -> new Answer());

		if (!answer.awaited && !isRecent(answer)) {
			answer.awaited = lookUp(address, answer);
		}

		return answer;
	}

	private boolean isRecent(final Answer answer) {
		return answer.known && nanoClock.getAsLong() - answer.staleAt < 0;
	}

	/* False when more names wait than there is room for, and the next one to ask for this one tries again */
	private boolean lookUp(final String address, final Answer answer) {
		try {
			lookups.execute(() -> {
				final long start = nanoClock.getAsLong();

				final Optional<Node> node = resolver.apply(address);

				settle(answer, node, start);
				answer.first.complete(node);
			});
			return true;
		} catch (RejectedExecutionException ex) {
			return false;
		}
	}

	private synchronized void settle(final Answer answer, final Optional<Node> node, final long start) {
		final long end = nanoClock.getAsLong();

		answer.node = node;
		answer.awaited = false;
		answer.known = true;
		answer.staleAt = end + Math.max(KEPT.toNanos(), (end - start) * REST_FACTOR);
	}

	private static Optional<Node> resolved(final String address) {
		try {
			return Optional.of(Node.fromAddress(address)).filter(node -> !node.getAddress().isUnresolved());
		} catch (URISyntaxException | UnknownHostException | IllegalArgumentException ex) {
			return Optional.empty();
		}
	}
}
