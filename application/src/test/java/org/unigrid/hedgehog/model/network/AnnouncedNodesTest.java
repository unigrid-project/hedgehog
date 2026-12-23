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

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import lombok.SneakyThrows;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import org.unigrid.hedgehog.model.geo.HostLiteral;

public class AnnouncedNodesTest {
	private static final String NAME = "localhost:52883";
	private static final String LITERAL = "127.0.0.1:52883";

	private final Queue<Runnable> waiting = new ArrayDeque<>();
	private final AtomicLong nanos = new AtomicLong(Long.MAX_VALUE - 1);
	private final AnnouncedNodes nodes = new AnnouncedNodes(waiting::add, nanos::get, AnnouncedNodesTest::node);

	@SneakyThrows
	private static Optional<Node> node() {
		return Optional.of(Node.fromAddress(LITERAL));
	}

	/* Only what stands for an address or is the one name there is */
	@SneakyThrows
	private static Optional<Node> node(final String address) {
		return NAME.equals(address) || HostLiteral.of(address).isPresent() ? Optional.of(Node.fromAddress(address))
			: Optional.empty();
	}

	@Property(tries = 50)
	public void needsNoLookupForAnAddress(@ForAll @IntRange(max = 255) int last, @ForAll boolean ip6) throws Exception {
		final String address = ip6 ? "[::" + Integer.toHexString(last) + "]:1" : "10.0.0." + last + ":1";

		assertThat(nodes.at(address), equalTo(Optional.of(Node.fromAddress(address))));
		assertThat(waiting, hasSize(0));
	}

	/* The host is what follows the at sign, and what precedes it may look like an address */
	@Example
	public void takesNoNameForAnAddress() {
		for (String address : List.of("10.0.0.1:x@localhost", "10.0.0.1:x@" + NAME, "10.0.0.1@" + NAME, "[::1]@" + NAME, "[::1]:x@" + NAME)) {
			waiting.clear();
			assertThat(nodes.at(address), equalTo(Optional.empty()));
			assertThat(address, waiting, hasSize(1));
		}
	}

	/* So a name whose server is slow holds a thread for a small part of the time only */
	@Example
	public void looksASlowNameUpAgainOnlyAfterALongerWhile() {
		final long took = Duration.ofSeconds(10).toNanos();
		final AnnouncedNodes slow = new AnnouncedNodes(waiting::add, nanos::get, name -> {
			nanos.addAndGet(took);
			return Optional.empty();
		});

		slow.at(NAME);
		waiting.remove().run();

		nanos.addAndGet(took * AnnouncedNodes.REST_FACTOR - 1);
		slow.at(NAME);
		assertThat(waiting, hasSize(0));

		nanos.incrementAndGet();
		slow.at(NAME);
		assertThat(waiting, hasSize(1));
	}

	@Example
	public void remembersANameForEachGridnodeThatTheTopologyHolds() {
		assertThat(AnnouncedNodes.MAX_NAMES, greaterThanOrEqualTo(Topology.MAX_GRIDNODES));
	}

	@Example
	public void looksANameUpOnceHoweverOftenItIsAskedForMeanwhile() {
		assertThat(nodes.at(NAME), equalTo(Optional.empty()));
		assertThat(nodes.at(NAME), equalTo(Optional.empty()));
		assertThat(waiting, hasSize(1));

		waiting.remove().run();

		assertThat(nodes.at(NAME), equalTo(node()));
		assertThat(waiting, hasSize(0));
	}

	/* The clock starts just before it wraps around, as the one of the system may */
	@Example
	public void keepsTheAnswerInUseWhileItIsLookedUpAgain() {
		nodes.at(NAME);
		waiting.remove().run();

		nanos.addAndGet(AnnouncedNodes.KEPT.toNanos() - 1);
		assertThat(nodes.at(NAME), equalTo(node()));
		assertThat(waiting, hasSize(0));

		nanos.incrementAndGet();
		assertThat(nodes.at(NAME), equalTo(node()));
		assertThat(waiting, hasSize(1));
	}

	@Example
	public void remembersForAsLongThatANameIsNoNode() {
		assertThat(nodes.at("a b:1"), equalTo(Optional.empty()));
		waiting.remove().run();

		assertThat(nodes.at("a b:1"), equalTo(Optional.empty()));
		assertThat(waiting, hasSize(0));
	}

	@Example
	public void forgetsTheNameAskedForLongestAgoWhenThereAreTooMany() {
		nodes.at(NAME);
		waiting.remove().run();

		for (int i = 1; i < AnnouncedNodes.MAX_NAMES; i++) {
			nodes.at("name-" + i);
		}

		assertThat(nodes.at(NAME), equalTo(node()));

		for (int i = 0; i < AnnouncedNodes.MAX_NAMES; i++) {
			nodes.at("other-" + i);
		}

		assertThat(nodes.at(NAME), equalTo(Optional.empty()));
	}

	@Example
	public void triesAgainWhenThereWasNoRoomForTheLookup() {
		final AtomicLong refused = new AtomicLong();
		final AnnouncedNodes crowded = new AnnouncedNodes(lookup -> {
			if (refused.getAndIncrement() == 0) {
				throw new RejectedExecutionException();
			}

			waiting.add(lookup);
		}, nanos::get, AnnouncedNodesTest::node);

		assertThat(crowded.at(NAME), equalTo(Optional.empty()));
		assertThat(waiting, hasSize(0));

		crowded.at(NAME);
		waiting.remove().run();
		assertThat(crowded.at(NAME), equalTo(node()));
	}
}
