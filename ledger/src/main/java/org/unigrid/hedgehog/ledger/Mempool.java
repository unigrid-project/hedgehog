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

package org.unigrid.hedgehog.ledger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/* Two things wait here. The transactions that are to go into the next blocks, and the heartbeats that show
   the chain is alive: blocks only come when they are needed, so a quiet chain makes none for a long while,
   and the heartbeats are how it can still be told from a stalled one. */
public final class Mempool {
	public static final int DEFAULT_MAX_PENDING = 10_000;

	/* At most this many transfers wait for one sender: one for each nonce from its next one up, and the window
	   moves up only as transfers are committed and dropped */
	public static final int NONCE_WINDOW = 16;

	private static final Rejection NOT_QUEUED = Rejection.of(
		"Not queued: one waits for this nonce, or it is outside the window or not covered");
	private static final Rejection WAITING = Rejection.of("Already waiting for a block");
	private static final Rejection TOO_MANY_VOTES = Rejection.of(
		"As many votes of this voter wait for a block as it may cast in a round");
	private static final Rejection FULL = Rejection.of(
		"This node has no room for more transactions now: send it again later");

	private final Map<Object, Transaction> pending = new LinkedHashMap<>();
	private final Map<AccountKey, Heartbeat> heartbeats = new HashMap<>();
	private final int maxPending;

	public Mempool() {
		this(DEFAULT_MAX_PENDING);
	}

	public Mempool(int maxPending) {
		this.maxPending = maxPending;
	}

	private record VoteSlot(AccountKey voter, AccountKey candidate) {
	}

	private record TransferSlot(AccountKey sender, long nonce) {
	}

	/* A slot is what a transaction is about: a mint by its reference, a vote by who votes on whom, a claim by the
	   legacy address, a transfer by its sender and nonce. A second one for the same slot has another id but could
	   never be applied after the first. */
	private static Object slotOf(Transaction transaction) {
		return switch (transaction) {
			case Mint mint -> mint.reference();
			case Vote vote -> new VoteSlot(vote.voter(), vote.candidate());
			case Claim claim -> claim.address();
			case Transfer transfer -> new TransferSlot(transfer.sender(), transfer.nonce());
		};
	}

	/* Whether this very transaction waits, as against another one for its slot */
	public synchronized boolean holds(Transaction transaction) {
		return transaction.equals(pending.get(slotOf(transaction)));
	}

	/* Empty when the transaction waits here now, otherwise why it does not */
	public synchronized Optional<Rejection> admit(Transaction transaction, LedgerState state) {
		return transaction instanceof Transfer transfer ? admitTransfer(transfer, state)
			: admitOther(transaction, state);
	}

	/* A transfer may wait for the ones before it. It is queued when its nonce lies in the window above the next
	   one, the state does not refuse it for any reason but its turn, and the balance covers it together with
	   everything else the sender has waiting. One for the same nonce replaces the first only by a higher fee. */
	private Optional<Rejection> admitTransfer(Transfer transfer, LedgerState state) {
		final Object slot = slotOf(transfer);
		final Transfer rival = pending.get(slot) instanceof Transfer found ? found : null;

		final Optional<Rejection> rejection = state.rejectionOfQueued(transfer)
			.or(() -> queueRejection(transfer, rival, state));

		if (rejection.isPresent()) {
			return rejection;
		}

		pending.put(slot, transfer);

		if (rival == null && pending.size() > maxPending && !makeRoomFor(transfer, state)) {
			pending.remove(slot);
			return Optional.of(FULL);
		}

		return Optional.empty();
	}

	private Optional<Rejection> queueRejection(Transfer transfer, Transfer rival, LedgerState state) {
		return (rival == null || rival.fee() < transfer.fee()) && inWindow(transfer, state)
			&& coveredByWaiting(transfer, rival, state) ? Optional.empty() : Optional.of(NOT_QUEUED);
	}

	/* A full pool drops its weakest transfer for a stronger newcomer. One that can be proposed is stronger than
	   one that waits behind a gap in its nonces, which may never fill and pays no fee, however high it bids;
	   between two of a kind the higher fee wins. The newest of equals goes, so what has waited longest stays. What the
	   newcomer itself waits for is never dropped, as it could not go in a block without. */
	private boolean makeRoomFor(Transfer newcomer, LedgerState state) {
		final Set<Object> ready = proposableSlots(state);
		final boolean newcomerReady = ready.contains(slotOf(newcomer));

		return weakestTransfer(ready, transfer -> !transfer.sender().equals(newcomer.sender())
			|| transfer.nonce() > newcomer.nonce())
			.filter(victim -> newcomerReady == ready.contains(slotOf(victim))
				? newcomer.fee() > victim.fee() : newcomerReady)
			.map(victim -> pending.remove(slotOf(victim)) != null).orElse(false);
	}

	/* A claim, a vote or a mint beats only a transfer that waits behind a gap */
	private boolean makeRoomForOther(LedgerState state) {
		final Set<Object> ready = proposableSlots(state);

		return weakestTransfer(ready, transfer -> !ready.contains(slotOf(transfer)))
			.map(victim -> pending.remove(slotOf(victim)) != null).orElse(false);
	}

	private Optional<Transfer> weakestTransfer(Set<Object> ready, Predicate<Transfer> droppable) {
		final Comparator<Transfer> byStrength = Comparator.<Transfer, Boolean>comparing(
			transfer -> ready.contains(slotOf(transfer))).thenComparingLong(Transfer::fee);

		return pending.values().stream().filter(Transfer.class::isInstance).map(Transfer.class::cast)
			.filter(droppable).reduce((first, second) -> byStrength.compare(first, second) < 0 ? first : second);
	}

	private Set<Object> proposableSlots(LedgerState state) {
		return proposable(Integer.MAX_VALUE, state).stream().map(Mempool::slotOf).collect(Collectors.toSet());
	}

	private static boolean inWindow(Transfer transfer, LedgerState state) {
		return transfer.nonce() - state.nonceOf(transfer.sender()) < NONCE_WINDOW;
	}

	/* What the sender has waiting, apart from the transfer this one replaces, may not pass what is left of the
	   balance after this one. The sum cannot wrap: a transfer whose amount and fee overflow is refused before it is
	   queued, and what a sender has waiting was covered together by its balance, which is a part of the supply and
	   fits a long. addExact says so loudly if that ever breaks, and the ledger then answers that the transaction
	   could not be checked. */
	private boolean coveredByWaiting(Transfer transfer, Transfer replaced, LedgerState state) {
		final long left = state.balanceOf(transfer.sender()) - transfer.amount() - transfer.fee();
		final long others = pending.values().stream().filter(Transfer.class::isInstance).map(Transfer.class::cast)
			.filter(waiting -> waiting != replaced && waiting.sender().equals(transfer.sender()))
			.mapToLong(waiting -> waiting.amount() + waiting.fee())
			.reduce(0L, Math::addExact);

		return others <= left;
	}

	/* Refuses what is already waiting, what the state refuses, and anything that would pass the limits: the
	   mempool as a whole, and the votes waiting from each validator, as many as it may cast in a round.
	   Votes already cast are the state's to count, and a waiting vote it would refuse never makes a block. */
	private Optional<Rejection> admitOther(Transaction transaction, LedgerState state) {
		final Object slot = slotOf(transaction);
		final Optional<Rejection> rejection = state.rejectionOf(transaction)
			.or(() -> waitingRejection(transaction, slot));

		if (rejection.isPresent()) {
			return rejection;
		}

		if (pending.size() >= maxPending && !makeRoomForOther(state)) {
			return Optional.of(FULL);
		}

		pending.put(slot, transaction);
		return Optional.empty();
	}

	private Optional<Rejection> waitingRejection(Transaction transaction, Object slot) {
		if (pending.containsKey(slot)) {
			return Optional.of(WAITING);
		}

		return exceedsVoteLimit(transaction) ? Optional.of(TOO_MANY_VOTES) : Optional.empty();
	}

	private boolean exceedsVoteLimit(Transaction transaction) {
		return transaction instanceof Vote vote && pending.values().stream()
			.filter(waiting -> waiting instanceof Vote other && other.voter().equals(vote.voter())).count()
			>= LedgerState.MAX_VOTES_PER_VALIDATOR;
	}

	/* Everything that waits, oldest first and left in place: it leaves when a block that holds it is committed.
	   The transfers of one sender are handed out in nonce order, in the places its transfers hold. */
	public synchronized List<Transaction> peek(int max) {
		return handOut(max, (sender, transfers) -> transfers);
	}

	/* What a block can take: as peek, but a sender's transfers only from its next nonce up to the first gap,
	   since one behind a gap cannot be applied before the missing one, which may never come. Such transfers would
	   take places from the rest and cost their sender nothing, as they never make a block. */
	public synchronized List<Transaction> proposable(int max, LedgerState state) {
		return handOut(max, (sender, transfers) -> runFrom(state.nonceOf(sender), transfers));
	}

	private static List<Transfer> runFrom(long next, List<Transfer> byNonce) {
		final List<Transfer> run = new ArrayList<>();

		for (final Transfer transfer : byNonce) {
			if (transfer.nonce() != next + run.size()) {
				break;
			}

			run.add(transfer);
		}

		return run;
	}

	private List<Transaction> handOut(int max, BiFunction<AccountKey, List<Transfer>, List<Transfer>> take) {
		final Map<AccountKey, ArrayDeque<Transfer>> byNonce = new HashMap<>();
		final List<Transaction> ordered = new ArrayList<>();

		transfersByNonce().forEach((sender, transfers) ->
			byNonce.put(sender, new ArrayDeque<>(take.apply(sender, transfers))));

		for (final Transaction waiting : pending.values()) {
			if (ordered.size() >= max) {
				break;
			}

			final Transaction next = waiting instanceof Transfer transfer ? byNonce.get(transfer.sender()).poll()
				: waiting;

			if (next != null) {
				ordered.add(next);
			}
		}

		return ordered;
	}

	private Map<AccountKey, List<Transfer>> transfersByNonce() {
		return pending.values().stream().filter(Transfer.class::isInstance).map(Transfer.class::cast)
			.sorted(Comparator.comparingLong(Transfer::nonce))
			.collect(Collectors.groupingBy(Transfer::sender));
	}

	public synchronized int size() {
		return pending.size();
	}

	public synchronized boolean holdsVotes() {
		return pending.values().stream().anyMatch(Vote.class::isInstance);
	}

	/* A vote counts only in a block of its own round, and a node dates the blocks it makes by its clock, so once the
	   round has passed for the node that holds the vote, no block of its own can take it */
	public synchronized void dropVotesBefore(long round) {
		pending.values().removeIf(waiting -> waiting instanceof Vote vote && vote.round() < round);
	}

	/* The tip moved, so what was pending is checked again against the new state, and every heartbeat, which
	   was for the old tip, is forgotten */
	public synchronized void removeCommitted(Block block, LedgerState state) {
		block.getTransactions().forEach(transaction -> pending.remove(slotOf(transaction)));
		pending.values().removeIf(transaction -> stale(transaction, state));
		transfersByNonce().forEach((sender, transfers) -> dropUncovered(transfers, state.balanceOf(sender)));
		heartbeats.clear();
	}

	/* The block may hold a transfer of the sender that never waited here, and leave too little for all that does. Taken
	   from the next nonce on, each stays that the balance covers together with those that stay before it. */
	private void dropUncovered(List<Transfer> byNonce, long balance) {
		long left = balance;

		for (final Transfer transfer : byNonce) {
			final long cost = transfer.amount() + transfer.fee();

			if (cost <= left) {
				left -= cost;
			} else {
				pending.remove(slotOf(transfer));
			}
		}
	}

	/* A queued transfer stays while it is still good for a later turn; the others must be good now */
	private static boolean stale(Transaction transaction, LedgerState state) {
		return transaction instanceof Transfer transfer ? state.rejectionOfQueued(transfer).isPresent()
			: state.rejectionOf(transaction).isPresent();
	}

	/* Only the latest heartbeat of each validator is kept, and only one for the current tip from a validator
	   of the current set */
	public synchronized boolean admit(Heartbeat heartbeat, LedgerState state) {
		if (!isCurrent(heartbeat, state)) {
			return false;
		}

		final Heartbeat last = heartbeats.get(heartbeat.validator());

		if (last != null && last.time() >= heartbeat.time()) {
			return false;
		}

		if (!heartbeat.hasValidSignature(state.chainId())) {
			return false;
		}

		heartbeats.put(heartbeat.validator(), heartbeat);
		return true;
	}

	public synchronized List<Heartbeat> heartbeats() {
		return new ArrayList<>(heartbeats.values());
	}

	/* Alive when more than 2/3 of the validators have said so for the current tip within the window, on
	   either side of now, so a heartbeat dated far ahead cannot hold the answer up */
	public synchronized boolean isProgressing(LedgerState state, long now, long window) {
		if (now < 0) {
			throw new IllegalArgumentException("A time is 0 or more, found " + now);
		}

		return heartbeats.values().stream()
			.filter(heartbeat -> isCurrent(heartbeat, state) && Math.abs(now - heartbeat.time()) <= window)
			.count() >= state.validators().quorum();
	}

	private static boolean isCurrent(Heartbeat heartbeat, LedgerState state) {
		return state.validators().contains(heartbeat.validator()) && heartbeat.height() == state.height()
			&& Arrays.equals(heartbeat.tipHash(), state.tipHash());
	}
}
