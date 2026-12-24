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

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import lombok.SneakyThrows;
import mockit.Mock;
import mockit.MockUp;
import net.jqwik.api.Example;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.BeforeContainer;
import net.jqwik.api.lifecycle.PropagationMode;
import org.apache.commons.lang3.SerializationUtils;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import org.unigrid.hedgehog.jqwik.MockitHook;
import org.unigrid.hedgehog.model.crypto.NetworkKey;
import org.unigrid.hedgehog.model.crypto.Signature;
import org.unigrid.hedgehog.model.crypto.SignatureForms;
import org.unigrid.hedgehog.model.network.codec.SporkWire;
import org.unigrid.hedgehog.model.spork.GridSpork;
import org.unigrid.hedgehog.model.spork.GridSpork.Type;
import org.unigrid.hedgehog.model.spork.MintSupply;
import org.unigrid.hedgehog.model.spork.PendingSporks;
import org.unigrid.hedgehog.model.spork.SporkDatabase;
import org.unigrid.hedgehog.model.spork.SporkLag;

/* A node that a board member reads from may hand out a forged stored spork in place of the true head: signed once by
   a board key, in the form of a build from before co-signatures, and carrying the log of the true head. The command
   line no longer takes such a head for one the network took, and a version made over it all the same carries that log
   and adds an entry of the forgery, which a current key signed, so every peer that holds the true head would take it
   but for the head itself: the entry that follows the stored log has to be the stored spork. */
@AddLifecycleHook(value = MockitHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class ForgedHeadReceptionTest {
	/* How far apart two proposals can be stamped that a node holds at one time */
	private static final Duration FURTHEST_APART = PendingSporks.LIFETIME.plus(PendingSporks.LEEWAY);

	private static final String PEER = "198.51.100.7";
	private static final Instant FIRST_MADE_AT = Instant.now().truncatedTo(ChronoUnit.MILLIS)
		.minus(PendingSporks.LIFETIME.multipliedBy(3));

	private static final Signature FIRST = keyPair();
	private static final Signature SECOND = keyPair();

	private final PublishSporkChannelHandler handler = new PublishSporkChannelHandler();

	@SneakyThrows
	private static Signature keyPair() {
		return new Signature();
	}

	@BeforeContainer
	private static void fakeTheBoard() {
		new MockUp<NetworkKey>() {
			@Mock public String[] getPublicKeys() {
				return new String[] { FIRST.getPublicKey(), SECOND.getPublicKey() };
			}
		};
	}

	/* A node with what it holds, as a peer reaches it. Each spork comes with a lag of its own, so that one refused
	   costs no turn of the next. */
	private final class Node {
		private final SporkDatabase database = SporkDatabase.builder().build();
		private final PendingSporks pending = new PendingSporks();

		private Node(GridSpork... stored) {
			for (GridSpork spork : stored) {
				database.set(SerializationUtils.clone(spork));
			}
		}

		private boolean receive(GridSpork spork) {
			return handler.receive(SporkWire.decode(SporkWire.encode(spork)), database, pending, new SporkLag(),
				PEER);
		}

		private GridSpork stored() {
			return database.get(Type.MINT_SUPPLY);
		}

		/* The bytes of both signatures, which no version is told by */
		private boolean holdsTheSignaturesOf(Node other) {
			return Arrays.equals(stored().getSignature(), other.stored().getSignature())
				&& Arrays.equals(stored().getCosignature(), other.stored().getCosignature());
		}
	}

	private static MintSupply.SporkData supplyOf(long maxSupply) {
		final MintSupply.SporkData data = new MintSupply.SporkData();

		data.setMaxSupply(BigDecimal.valueOf(maxSupply));
		return data;
	}

	/* What a build from before co-signatures stored: signed once, over its Java serialization */
	@SneakyThrows
	private static GridSpork ofAnEarlierBuild(GridSpork spork, Signature signer) {
		spork.setFlags((short) 0);
		spork.setCosignature(null);
		spork.setSignature(signer.sign(spork.getSignable()));
		return spork;
	}

	private static GridSpork firstVersion() {
		return cosigned(proposalOver(null, 10, FIRST_MADE_AT));
	}

	/* Hours ago, so that siblings made a proposal's lifetime and more after it are not stamped ahead of the clock,
	   which no node takes */
	private static GridSpork secondVersionHoursAgo() {
		return cosigned(proposalOver(firstVersion(), 20, FIRST_MADE_AT.plusSeconds(1)));
	}

	/* The next version as the command line makes it, at the time given or else now */
	@SneakyThrows
	private static GridSpork proposalOver(GridSpork stored, long maxSupply, Instant at) {
		final GridSpork spork = GridSpork.nextVersion(Type.MINT_SUPPLY, stored, Optional.empty());

		spork.setData(supplyOf(maxSupply));
		Optional.ofNullable(at).ifPresent(spork::setTimeStamp);
		spork.sign(FIRST.getPrivateKey());
		return spork;
	}

	private static GridSpork proposalOver(GridSpork stored, long maxSupply) {
		return proposalOver(stored, maxSupply, null);
	}

	@SneakyThrows
	private static GridSpork cosigned(GridSpork proposal) {
		final GridSpork spork = SerializationUtils.clone(proposal);

		spork.cosign(SECOND.getPrivateKey());
		return spork;
	}

	/* The versions the network took, one over the other */
	private static List<GridSpork> versions(int count) {
		final List<GridSpork> versions = new ArrayList<>(List.of(firstVersion()));

		while (versions.size() < count) {
			versions.add(cosigned(proposalOver(versions.getLast(), 10L * versions.size())));
		}

		return versions;
	}

	/* The version after the head as a node that is not honest hands it out */
	private static GridSpork forgedOver(GridSpork head) {
		final GridSpork forged = SerializationUtils.clone(head);

		forged.setData(supplyOf(1_000_000_000));
		forged.setTimeStamp(head.getTimeStamp().plusMillis(1));
		return ofAnEarlierBuild(forged, FIRST);
	}

	@Example
	public void shouldRefuseAProposalAndASporkWhoseLogGoesOnWithAForgedHead() {
		final GridSpork head = versions(3).getLast();
		final GridSpork forged = forgedOver(head);
		final GridSpork proposal = proposalOver(forged, 20);
		final Node node = new Node(head);

		assertThat(forged.isTakenByTheNetwork(), is(false));
		assertThat(node.receive(proposal), is(false));
		assertThat(node.pending.list(), empty());
		assertThat(node.receive(cosigned(proposal)), is(false));
		assertThat(node.stored().getSignable(), equalTo(head.getSignable()));
	}

	@Example
	public void shouldRefuseAForgedHeadThatSignsOverTheVersionBeforeTheStoredOne() {
		final List<GridSpork> versions = versions(3);
		final GridSpork proposal = proposalOver(forgedOver(versions.get(1)), 20);
		final Node node = new Node(versions.getLast());

		assertThat(node.receive(proposal), is(false));
		assertThat(node.receive(cosigned(proposal)), is(false));
		assertThat(node.stored().getSignable(), equalTo(versions.getLast().getSignable()));
	}

	@Example
	public void shouldTakeTheNextVersionOverTheStoredOne() {
		for (GridSpork head : versions(3)) {
			final GridSpork proposal = proposalOver(head, 99);
			final Node node = new Node(head);

			assertThat(node.receive(proposal), is(true));
			assertThat(node.pending.list(), contains(proposal));
			assertThat(node.receive(cosigned(proposal)), is(true));
			assertThat(node.stored().getSignable(), equalTo(proposal.getSignable()));
		}
	}

	/* A proposal is held over the version it was made from only, which a node that is behind takes first */
	@Example
	public void shouldCatchUpOverSeveralVersionsAtOnce() {
		final List<GridSpork> versions = versions(5);
		final GridSpork proposal = proposalOver(versions.getLast(), 99);

		for (GridSpork behind : versions.subList(0, versions.size() - 1)) {
			final Node node = new Node(behind);

			assertThat(node.receive(proposal), is(false));
			assertThat(node.receive(versions.getLast()), is(true));
			assertThat(node.stored().getSignable(), equalTo(versions.getLast().getSignable()));
			assertThat(node.receive(proposal), is(true));
		}
	}

	/* A node can as well hand out the version before the head, which the network did take. A version over it is a
	   sibling of the head that undoes its change, and once a proposal made along with the head could no longer be
	   waiting, no race between two co-signers explains it. */
	@Example
	public void shouldRefuseASiblingThatChangesTheStoredSporkOnceAProposalOfItsTimeIsGone() {
		final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		final GridSpork before = cosigned(proposalOver(firstVersion(), 20,
			now.minus(PendingSporks.LIFETIME.multipliedBy(2))));
		final GridSpork head = cosigned(proposalOver(before, 30, now.minus(FURTHEST_APART).minusSeconds(1)));
		final GridSpork rollback = proposalOver(before, 99, now);
		final Node node = new Node(head);

		assertThat(node.receive(rollback), is(false));
		assertThat(node.receive(cosigned(rollback)), is(false));
		assertThat(node.stored().getSignable(), equalTo(head.getSignable()));
	}

	/* Two board members can co-sign different proposals over one version on two nodes before either node hears of the
	   other. Every node takes the newer of them, as long as both can have waited at one time. */
	@Example
	public void shouldConvergeOnTheNewerOfTwoVersionsCosignedOverTheSameVersion() {
		final GridSpork base = secondVersionHoursAgo();
		final GridSpork older = cosigned(proposalOver(base, 30, base.getTimeStamp().plusSeconds(1)));
		final GridSpork newer = cosigned(proposalOver(base, 40, older.getTimeStamp().plus(FURTHEST_APART)));
		final GridSpork tooLate = cosigned(proposalOver(base, 50, older.getTimeStamp().plus(FURTHEST_APART)
			.plusMillis(1)));

		for (List<GridSpork> arrivals : List.of(List.of(older, newer), List.of(newer, older))) {
			final Node node = new Node(base);

			arrivals.forEach(node::receive);
			assertThat(node.stored().getSignable(), equalTo(newer.getSignable()));
		}

		assertThat(new Node(older).receive(newer), is(true));
		assertThat(new Node(newer).receive(older), is(false));
		assertThat(new Node(older).receive(tooLate), is(false));
	}

	@SneakyThrows
	private static GridSpork renewalOf(GridSpork stored, Instant at) {
		final GridSpork renewal = SerializationUtils.clone(stored);

		renewal.renew();
		renewal.setTimeStamp(at);
		renewal.sign(FIRST.getPrivateKey());
		return cosigned(renewal);
	}

	/* Two versions that make the same change over the same version, as two renewals of it do, settle by time, however
	   far apart they were made */
	@Example
	public void shouldSettleSiblingsThatMakeTheSameChangeByTheirTimeStamps() {
		final GridSpork head = secondVersionHoursAgo();
		final GridSpork older = renewalOf(head, head.getTimeStamp().plusMillis(1));
		final GridSpork newer = renewalOf(head, head.getTimeStamp().plusMillis(2));
		final GridSpork muchLater = renewalOf(head, older.getTimeStamp().plus(PendingSporks.LIFETIME.multipliedBy(2)));

		assertThat(new Node(older).receive(newer), is(true));
		assertThat(new Node(newer).receive(older), is(false));
		assertThat(new Node(older).receive(muchLater), is(true));
	}

	/* A renewal moves the stored head to a new time, a next version changes it, and two board members can co-sign one
	   each over the head that their nodes hold. Both are made from the same retired head, which the log of each
	   tells, and the next version is the one that every node takes, whichever of the two is newer: the renewal has
	   the data of the head, and would undo the change. */
	@Example
	public void shouldSettleARenewalAndANextVersionOverOneVersionOnTheNextVersion() {
		final GridSpork head = secondVersionHoursAgo();
		final GridSpork change = cosigned(proposalOver(head, 30, head.getTimeStamp().plusSeconds(1)));
		final GridSpork laterRenewal = renewalOf(head, change.getTimeStamp().plusMillis(1));
		final GridSpork renewal = renewalOf(head, head.getTimeStamp().plusSeconds(1));
		final GridSpork laterChange = cosigned(proposalOver(head, 30, renewal.getTimeStamp().plusMillis(1)));

		for (GridSpork sibling : List.of(change, laterRenewal, renewal, laterChange)) {
			assertThat(new Node(head).receive(sibling), is(true));
		}

		assertThat(List.of(new Node(change).receive(laterRenewal), new Node(laterRenewal).receive(change),
			new Node(renewal).receive(laterChange), new Node(laterChange).receive(renewal)),
			equalTo(List.of(false, true, true, false)));
	}

	/* The renewals of a head that a board member can make beside a change of it and the version after that: before
	   the change, between the two, and after both */
	private static List<GridSpork> renewalsAround(GridSpork head, GridSpork change, GridSpork next) {
		return List.of(renewalOf(head, change.getTimeStamp().minusMillis(1)),
			renewalOf(head, change.getTimeStamp().plus(Duration.ofMinutes(2))),
			renewalOf(head, next.getTimeStamp().plus(Duration.ofMinutes(5))));
	}

	/* A board member renews every spork that a node holds in one run, and a node that has not yet heard of a change
	   hands out the version before it. The renewal of that version has its data, so a node that took it in the
	   place of the change would refuse the version after the change for good, as the log of that one names the
	   change and not the renewal, while the nodes that hold that version refuse the renewal. The change keeps its
	   place and takes that of the renewal, so every node goes on to the version after it. */
	@Example
	public void shouldGoOnToTheVersionAfterAChangeWhereARenewalOfTheVersionBeforeItIsHeld() {
		final GridSpork head = secondVersionHoursAgo();
		final GridSpork change = cosigned(proposalOver(head, 30, head.getTimeStamp().plusSeconds(1)));
		final GridSpork next = cosigned(proposalOver(change, 40, change.getTimeStamp().plus(Duration.ofMinutes(5))));

		for (GridSpork renewal : renewalsAround(head, change, next)) {
			final Node onTheChange = new Node(change);
			final Node onTheRenewal = new Node(renewal);
			final Node onTheNext = new Node(next);

			assertThat(List.of(onTheChange.receive(renewal), onTheChange.receive(next)),
				equalTo(List.of(false, true)));
			assertThat(List.of(onTheRenewal.receive(change), onTheRenewal.receive(next)),
				equalTo(List.of(true, true)));
			assertThat(onTheNext.receive(renewal), is(false));

			for (Node node : List.of(onTheChange, onTheRenewal, onTheNext)) {
				assertThat(node.stored().getSignable(), equalTo(next.getSignable()));
			}
		}
	}

	/* In whatever order the three reach a node that holds the head. Every peer sends what it holds again every few
	   minutes, so each comes a second time: the version after the change is refused by a node that holds the
	   renewal, and taken once the change took the place of that. */
	@Example
	public void shouldEndOnTheVersionAfterAChangeInWhateverOrderARenewalComes() {
		final GridSpork head = secondVersionHoursAgo();
		final GridSpork change = cosigned(proposalOver(head, 30, head.getTimeStamp().plusSeconds(1)));
		final GridSpork next = cosigned(proposalOver(change, 40, change.getTimeStamp().plus(Duration.ofMinutes(5))));

		for (GridSpork renewal : renewalsAround(head, change, next)) {
			for (List<GridSpork> arrivals : List.of(List.of(change, renewal, next),
				List.of(change, next, renewal), List.of(renewal, change, next), List.of(renewal, next, change),
				List.of(next, change, renewal), List.of(next, renewal, change))) {

				final Node node = new Node(head);

				arrivals.forEach(node::receive);
				arrivals.forEach(node::receive);
				assertThat(node.stored().getSignable(), equalTo(next.getSignable()));
			}
		}
	}

	/* A next version takes the place of a renewal that is newer than it only while a proposal made along with it
	   could still be waiting, as two versions with other data do. A renewal never takes the place of a next version,
	   however much later it was made, and not of one that sets the data of the head again either: that is a
	   version all the same, which the one after it names. */
	@Example
	public void shouldTakeANextVersionOverANewerRenewalOnlyWhileBothCanHaveWaited() {
		final GridSpork head = secondVersionHoursAgo();
		final GridSpork change = cosigned(proposalOver(head, 30, head.getTimeStamp().plusSeconds(1)));
		final GridSpork sameData = cosigned(proposalOver(head, 20, head.getTimeStamp().plusSeconds(1)));
		final GridSpork inTime = renewalOf(head, change.getTimeStamp().plus(FURTHEST_APART));
		final GridSpork tooLate = renewalOf(head, change.getTimeStamp().plus(FURTHEST_APART).plusMillis(1));

		assertThat(List.of(new Node(inTime).receive(change), new Node(tooLate).receive(change)),
			equalTo(List.of(true, false)));
		assertThat(List.of(new Node(change).receive(inTime), new Node(change).receive(tooLate),
			new Node(sameData).receive(inTime), new Node(sameData).receive(tooLate)),
			equalTo(List.of(false, false, false, false)));
	}

	/* The board signs the data of a database again as first versions, which two board members can make on two
	   machines hours apart. There is no version before them that the later one could undo, so the newer wins. */
	@Example
	public void shouldSettleFirstVersionsMadeFarApartByTheirTimeStamps() {
		final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		final GridSpork older = cosigned(proposalOver(null, 10, now.minus(PendingSporks.LIFETIME.multipliedBy(3))));
		final GridSpork newer = cosigned(proposalOver(null, 20, now));

		assertThat(new Node(older).receive(newer), is(true));
		assertThat(new Node(newer).receive(older), is(false));
		assertThat(new Node(older).stored().getSignable(), equalTo(older.getSignable()));
	}

	/* The signatures are no part of what is signed, so one version can be had as two heads that differ in a signature
	   only: a board member who co-signs a proposal twice makes two co-signatures, as the nonces differ, and whoever
	   holds a head makes a copy with the other value of s, which verifies as well for the types that take a signature
	   in either form. The time stamp of such heads is one, so neither is newer than the other. */
	private static List<GridSpork> rivalsOf(GridSpork head, GridSpork proposal) {
		final GridSpork otherS = SerializationUtils.clone(head);

		otherS.setCosignature(SignatureForms.withTheOtherS(head.getCosignature()));
		return List.of(cosigned(proposal), otherS);
	}

	/* Neither head is newer than the other, so neither takes the place of the other: a node keeps the bytes that it
	   has, however often its peers send theirs. Both nodes hold one version all the same, which the next version
	   shows: made over the head of either node, it is taken by both, and they hold the same bytes from then on. */
	private void keepsItsHeadUntilTheNextVersion(GridSpork base, GridSpork head, GridSpork rival, GridSpork over) {
		final Node west = new Node(base);
		final Node east = new Node(base);
		final GridSpork next = cosigned(proposalOver(over, 40));

		assertThat(rival.getSignable(), equalTo(head.getSignable()));
		assertThat(List.of(west.receive(head), east.receive(rival)), equalTo(List.of(true, true)));

		/* As every node republishes the head that it holds */
		assertThat(List.of(west.receive(east.stored()), east.receive(west.stored())),
			equalTo(List.of(false, false)));
		assertThat(west.holdsTheSignaturesOf(east), is(false));

		assertThat(List.of(west.receive(next), east.receive(next)), equalTo(List.of(true, true)));
		assertThat(west.holdsTheSignaturesOf(east), is(true));
	}

	@Example
	public void shouldKeepOneOfTwoHeadsOfOneVersionUntilTheNextVersionOverEitherOfThem() {
		final GridSpork base = secondVersionHoursAgo();
		final GridSpork proposal = proposalOver(base, 30, base.getTimeStamp().plusSeconds(1));
		final GridSpork head = cosigned(proposal);

		for (GridSpork rival : rivalsOf(head, proposal)) {
			keepsItsHeadUntilTheNextVersion(base, head, rival, head);
			keepsItsHeadUntilTheNextVersion(base, head, rival, rival);
		}
	}

	/* A version over a head carries that head in its log, signatures included, and a node takes it if the entry is of
	   the version that the node holds. Whichever head a board member built on, every node that holds one of the two
	   takes the version. */
	@Example
	public void shouldTakeTheNextVersionOverEitherHeadOfOneVersion() {
		final GridSpork base = secondVersionHoursAgo();
		final GridSpork proposal = proposalOver(base, 30, base.getTimeStamp().plusSeconds(1));
		final GridSpork head = cosigned(proposal);
		final List<Boolean> taken = new ArrayList<>();

		for (GridSpork rival : rivalsOf(head, proposal)) {
			final List<GridSpork> heads = List.of(head, rival);
			final List<GridSpork> successors = heads.stream().map(over -> cosigned(proposalOver(over, 40))).toList();

			for (GridSpork held : heads) {
				successors.forEach(successor -> taken.add(new Node(held).receive(successor)));
			}
		}

		assertThat(taken, equalTo(Collections.nCopies(8, true)));
	}

	/* A proposal waits on every node for its co-signature, and a renewal moves the head to a new time. Both log the
	   head as the board member read it from a node, and a node that holds the other head of the version takes them as
	   made from the head that it holds. */
	@Example
	public void shouldTakeAProposalAndARenewalOverEitherHeadOfOneVersion() {
		final GridSpork base = secondVersionHoursAgo();
		final GridSpork proposal = proposalOver(base, 30, base.getTimeStamp().plusSeconds(1));
		final GridSpork head = cosigned(proposal);
		final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		final List<Boolean> taken = new ArrayList<>();

		for (GridSpork rival : rivalsOf(head, proposal)) {
			for (List<GridSpork> heads : List.of(List.of(head, rival), List.of(rival, head))) {
				final Node node = new Node(heads.getFirst());
				final GridSpork renewal = renewalOf(heads.getLast(), now);

				taken.add(renewal.isRenewalOf(node.stored()));
				taken.add(node.receive(proposalOver(heads.getLast(), 40)));
				taken.add(node.receive(renewal));
			}
		}

		assertThat(taken, equalTo(Collections.nCopies(12, true)));
	}

	@Example
	public void shouldTakeTheFirstVersionWhenNothingIsStored() {
		final Node node = new Node();
		final GridSpork proposal = proposalOver(null, 99);

		assertThat(node.receive(proposal), is(true));
		assertThat(node.receive(cosigned(proposal)), is(true));
	}
}
