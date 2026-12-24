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

package org.unigrid.hedgehog.proxy.chain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.jqwik.api.statistics.Statistics;
import org.unigrid.hedgehog.proxy.Padding;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;

/* A chain beside what its rules make of the same operations: where every feed stands, what waits past a gap and what
   is kept. After each operation all that the chain shows has to agree with it. */
final class ChainModel {
	static final int WRITERS = 4;
	static final int MAX_ENTRY_BYTES = 4 * ChainFixtures.ENTRY_SIZE;
	static final int WINDOW_SECONDS = 10;

	private static final long NOW = 1_750_000_000_000L;
	private static final long WINDOW = WINDOW_SECONDS * Entry.STAMP_MILLIS;
	private static final ChainId CHAIN = ChainFixtures.chainId(1);
	private static final List<WriterKey> KEYS = IntStream.rangeClosed(1, WRITERS).mapToObj(ChainFixtures::key).toList();
	private static final Comparator<Entry> ORDER = Comparator.comparingLong(ChainModel::stamp)
		.thenComparing(ChainModel::writer).thenComparingLong(ChainModel::seq);

	/* What is wrong with an entry. A forked one is a second entry its writer signed for the same place, which links to
	   nothing. */
	enum Flaw {
		NONE, UNSIGNED, FORKED, BACKDATED, ELSEWHERE, OVERSIZED, ODD, SUBSECOND
	}

	/* What a chain goes through that no admission tells */
	enum Event {
		RELEASED, SQUEEZED, STRAYED, ANCHORED, SKIPPED, FORGOTTEN
	}

	record Draft(int writer, int place, Flaw flaw, boolean larger, int leadSeconds, boolean last) {
		/* An entry so many places after the next one of its feed. Its writer signs it with that size, stamp and mark
		   unless it signed the entry before, as it signs only one for each place. */
	}

	private final AtomicLong clock = new AtomicLong(NOW);
	private final ChainLimits limits;
	private final Chain chain;

	/* All that each writer signed, one entry after the other, whether the chain was ever offered it or not */
	private final Map<WriterId, List<Entry>> feeds = new HashMap<>();
	private final Map<WriterId, Head> heads = new HashMap<>();

	/* The latest stamp that each feed took or skipped, which nothing that follows may be older than. It is unknown to a
	   feed that somebody named the head of, unless nothing follows that. */
	private final Map<WriterId, Long> latest = new HashMap<>();
	private final Map<WriterId, NavigableMap<Long, Entry>> waiting = new HashMap<>();

	/* All that the feeds took or skipped */
	private final Set<Entry> seen = new HashSet<>();
	private List<Entry> kept = List.of();

	ChainModel(long capacityBytes) {
		limits = new ChainLimits(capacityBytes, WINDOW_SECONDS, MAX_ENTRY_BYTES);
		chain = new Chain(CHAIN, limits, clock::get);

		for (final WriterKey key : KEYS) {
			feeds.put(key.id(), new ArrayList<>());
			waiting.put(key.id(), new TreeMap<>());
		}
	}

	void pass(long millis) {
		clock.addAndGet(millis);
	}

	void trim() {
		chain.trim();
		dropAged();
		assertAgrees();
	}

	void check(Draft draft, long pendingBytes) {
		final Entry entry = entry(draft);

		dropAged();
		assertThat(chain.check(entry, pendingBytes), is(answer(entry, draft.flaw(), pendingBytes)));
		assertAgrees();
	}

	void offer(Draft draft) {
		final Entry entry = entry(draft);

		dropAged();

		final Admission answer = answer(entry, draft.flaw(), 0);
		final Offer offer = chain.offer(entry);

		assertThat(offer.admission(), is(answer));
		assertThat(offer.appended(), equalTo(answer == Admission.ACCEPTED ? take(entry) : List.of()));

		if (answer == Admission.AHEAD) {
			waiting.get(writer(entry)).putIfAbsent(seq(entry), entry);
		}

		assertAgrees();
		Statistics.collect(answer);
	}

	/* A writer that has no head, whatever the chain refused or holds of it, starts after any head */
	void anchor(int writer, int place, boolean last) {
		final Entry entry = entry(new Draft(writer, place, Flaw.NONE, false, 0, last));
		final boolean starts = !heads.containsKey(writer(entry));

		assertThat(chain.anchor(writer(entry), head(entry)), is(starts));

		if (starts) {
			start(entry);
			latest.put(writer(entry), entry.header().last() ? stamp(entry) : Long.MIN_VALUE);
			Statistics.collect(Event.ANCHORED);
		}

		assertAgrees();
	}

	void expireGaps() {
		final Set<Gap> gaps = new HashSet<>();

		waiting.forEach((writer, waits) -> {
			dropStrays(writer);

			if (!waits.isEmpty() && age(waits.firstEntry().getValue()) > WINDOW) {
				final Entry last = waits.values().stream().filter(entry -> entry.header().last()).findFirst()
					.orElse(waits.lastEntry().getValue());

				gaps.add(new Gap(writer, next(writer), seq(last), waits.values().stream()
					.map(entry -> entry.header().tag()).collect(Collectors.toSet())));
				waits.values().forEach(entry -> latest.merge(writer, stamp(entry), Math::max));
				seen.addAll(waits.values());
				waits.clear();
				start(last);
				Statistics.collect(Event.SKIPPED);
			}
		});

		assertThat(new HashSet<>(chain.expireGaps()), equalTo(gaps));
		assertAgrees();
	}

	/* Once a writer is forgotten, all that it wrote is too old to start its feed again */
	void forgetEnded(int leadMillis) {
		final long cutoff = clock.get() - WINDOW + leadMillis;
		final Map<WriterId, Head> ended = heads.entrySet().stream().filter(feed -> feed.getValue().last()
			&& latest.get(feed.getKey()) < Math.min(cutoff, clock.get() - WINDOW))
			.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

		assertThat(chain.forgetEnded(cutoff), equalTo(ended.keySet()));
		heads.keySet().removeAll(ended.keySet());
		latest.keySet().removeAll(ended.keySet());
		waiting.forEach((writer, waits) -> waits.keySet().removeIf(seq -> ended.containsKey(writer)));
		kept = kept.stream().filter(entry -> !ended.containsKey(writer(entry))).toList();
		assertAgrees();

		seen.stream().filter(entry -> ended.containsKey(writer(entry))).forEach(entry -> {
			assertThat(chain.offer(entry).admission(), is(Admission.EXPIRED));
			dropAged();
		});

		ended.forEach((writer, head) -> Statistics.collect(Event.FORGOTTEN));
	}

	private Entry entry(Draft draft) {
		final WriterKey key = KEYS.get(draft.writer());
		final List<Entry> feed = feeds.get(key.id());
		final int seq = (int) Math.max(0, next(key.id()) + draft.place());
		final long now = clock.get() - Math.floorMod(clock.get(), Entry.STAMP_MILLIS);

		while (feed.size() <= seq) {
			final long prev = feed.isEmpty() ? 0 : feed.getLast().hash();
			final long earliest = feed.isEmpty() ? 0 : stamp(feed.getLast());

			feed.add(key.sign(new EntryHeader(CHAIN, key.id(), feed.size(), prev,
				Math.max(earliest, now + draft.leadSeconds() * Entry.STAMP_MILLIS),
				new Tag(Arrays.copyOf(new byte[] { (byte) (feed.size() % 3) }, Tag.SIZE)),
				draft.last() && feed.size() == seq), Padding.padded(new byte[draft.larger()
				? ChainFixtures.ENTRY_SIZE : 0], MAX_ENTRY_BYTES)));
		}

		return flawed(key, feed.get(seq), draft.flaw());
	}

	private Entry flawed(WriterKey key, Entry entry, Flaw flaw) {
		final EntryHeader header = entry.header();
		final byte[] payload = entry.payload();

		return switch (flaw) {
			case NONE -> entry;
			case UNSIGNED -> new Entry(header, payload, entry.hash(), new byte[Entry.SIGNATURE_SIZE]);
			case FORKED -> signed(key, CHAIN, header, header.prev() + 1, stamp(entry), payload);
			case BACKDATED -> signed(key, CHAIN, header, header.prev(), backdated(entry), payload);
			case ELSEWHERE -> signed(key, ChainFixtures.chainId(2), header, header.prev(), stamp(entry), payload);
			case OVERSIZED -> signed(key, CHAIN, header, header.prev(), stamp(entry), new byte[MAX_ENTRY_BYTES]);
			case ODD -> signed(key, CHAIN, header, header.prev(), stamp(entry), new byte[payload.length - 1]);
			case SUBSECOND -> signed(key, CHAIN, header, header.prev(), stamp(entry) + 1, payload);
		};
	}

	/* A second before the latest that the feed knows. After a head that somebody named no feed can tell that the time
	   ran back, so there the writer stamps its entry as it should. */
	private long backdated(Entry entry) {
		final long known = latest.getOrDefault(writer(entry), Long.MIN_VALUE);

		return known > 0 ? known - Entry.STAMP_MILLIS : stamp(entry);
	}

	private static Entry signed(WriterKey key, ChainId chainId, EntryHeader header, long prev, long stamp,
		byte[] payload) {

		return key.sign(new EntryHeader(chainId, key.id(), header.seq(), prev, stamp, header.tag(), header.last()),
			payload);
	}

	/* What an entry gets for what is wrong with it, else for its age, and else for its place in the feed */
	private Admission answer(Entry entry, Flaw flaw, long pendingBytes) {
		return switch (flaw) {
			case ELSEWHERE -> Admission.WRONG_CHAIN;
			case OVERSIZED -> Admission.TOO_LARGE;
			case ODD, SUBSECOND -> Admission.MALFORMED;
			default -> {
				if (Math.abs(age(entry)) > WINDOW) {
					yield age(entry) > 0 ? Admission.EXPIRED : Admission.FUTURE;
				}

				yield answerInFeed(entry, flaw, pendingBytes);
			}
		};
	}

	private Admission answerInFeed(Entry entry, Flaw flaw, long pendingBytes) {
		final Head head = heads.get(writer(entry));
		final long place = seq(entry) - next(writer(entry));

		if (place < -1) {
			return Admission.REPLAYED;
		}

		if (place == -1) {
			return entry.hash() == head.hash() ? Admission.DUPLICATE : Admission.BROKEN;
		}

		if (head != null && head.last() || place == 0 && !follows(entry, head)) {
			return Admission.BROKEN;
		}

		if (flaw == Flaw.UNSIGNED) {
			return Admission.NOT_AUTHENTIC;
		}

		final long room = limits.capacityBytes() + (isLarger(entry) ? 0 : limits.reserveBytes());
		final boolean fits = bytes(kept) + pendingBytes + entry.size() <= room
			&& (place == 0 || heldBytes() + entry.size() <= limits.bufferBytes());

		return !fits ? Admission.FULL : place == 0 ? Admission.ACCEPTED : Admission.AHEAD;
	}

	/* The entry and all that waited right behind it, link by link. What waited for the same places without linking is
	   lost, and all of it once the feed ended. Only what waited comes in without room for it. */
	private List<Entry> take(Entry entry) {
		final WriterId writer = writer(entry);
		final List<Entry> taken = new ArrayList<>();

		for (Entry next = entry; next != null; next = waiting.get(writer).remove(next(writer))) {
			if (!follows(next, heads.get(writer))) {
				Statistics.collect(Event.STRAYED);
				break;
			}

			taken.add(next);
			heads.put(writer, head(next));
			latest.put(writer, stamp(next));
			seen.add(next);
			kept = squeezed(Stream.concat(kept.stream(), Stream.of(next)).sorted(ORDER).toList());
		}

		if (taken.size() > 1) {
			Statistics.collect(Event.RELEASED);
		}

		dropStrays(writer);
		return taken;
	}

	/* The newest of the larger entries that fit the capacity, and of those and the smaller ones the newest that fit the
	   capacity and the reserve */
	private List<Entry> squeezed(List<Entry> entries) {
		final List<Entry> larger = newest(entries.stream().filter(ChainModel::isLarger).toList(), limits.capacityBytes());
		final List<Entry> left = newest(entries.stream().filter(entry -> !isLarger(entry) || larger.contains(entry))
			.toList(), limits.capacityBytes() + limits.reserveBytes());

		if (left.size() < entries.size()) {
			Statistics.collect(Event.SQUEEZED);
		}

		return left;
	}

	private static List<Entry> newest(List<Entry> inOrder, long room) {
		return IntStream.rangeClosed(0, inOrder.size()).mapToObj(from -> inOrder.subList(from, inOrder.size()))
			.filter(entries -> bytes(entries) <= room).findFirst().orElseThrow();
	}

	private void assertAgrees() {
		assertThat(chain.entries(), equalTo(kept));
		assertThat(chain.heads(), equalTo(heads));
		assertThat(chain.bytes(), is(bytes(kept)));
		assertThat(chain.bytes(), is(lessThanOrEqualTo(limits.capacityBytes() + limits.reserveBytes())));
		assertThat(ChainFixtures.largerBytes(chain), is(lessThanOrEqualTo(limits.capacityBytes())));
		assertThat(chain.heldBytes(), is(heldBytes()));
		assertThat(chain.heldBytes(), is(lessThanOrEqualTo(limits.bufferBytes())));
		feeds.keySet().forEach(writer -> assertThat(chain.range(writer, 0, Long.MAX_VALUE),
			equalTo(kept.stream().filter(entry -> writer(entry).equals(writer)).toList())));
	}

	/* The feed goes on after an entry it never saw linked, and the writer goes on from there as well, also where a
	   forked entry took the place of its own */
	private void start(Entry entry) {
		final List<Entry> feed = feeds.get(writer(entry));

		heads.put(writer(entry), head(entry));

		if (!feed.get((int) seq(entry)).equals(entry)) {
			feed.subList((int) seq(entry), feed.size()).clear();
			feed.add(entry);
		}
	}

	private void dropStrays(WriterId writer) {
		final Head head = heads.get(writer);

		if (head != null && waiting.get(writer).keySet().removeIf(seq -> head.last() || seq <= head.seq())) {
			Statistics.collect(Event.STRAYED);
		}
	}

	private void dropAged() {
		kept = kept.stream().filter(entry -> age(entry) <= WINDOW).toList();
	}

	private boolean follows(Entry entry, Head head) {
		return head == null ? entry.header().prev() == 0
			: !head.last() && entry.header().prev() == head.hash() && stamp(entry) >= latest.get(writer(entry));
	}

	private static Head head(Entry entry) {
		return new Head(seq(entry), entry.hash(), stamp(entry), entry.header().last());
	}

	private long next(WriterId writer) {
		return heads.containsKey(writer) ? heads.get(writer).seq() + 1 : 0;
	}

	private long age(Entry entry) {
		return clock.get() - stamp(entry);
	}

	private long heldBytes() {
		return waiting.values().stream().mapToLong(waits -> bytes(waits.values())).sum();
	}

	private static long bytes(Collection<Entry> entries) {
		return entries.stream().mapToLong(Entry::size).sum();
	}

	private static boolean isLarger(Entry entry) {
		return entry.size() > ChainFixtures.ENTRY_SIZE;
	}

	private static WriterId writer(Entry entry) {
		return entry.header().writer();
	}

	private static long seq(Entry entry) {
		return entry.header().seq();
	}

	private static long stamp(Entry entry) {
		return entry.header().timestamp();
	}
}
