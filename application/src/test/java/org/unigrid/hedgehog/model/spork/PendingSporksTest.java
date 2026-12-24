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

package org.unigrid.hedgehog.model.spork;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.SneakyThrows;
import mockit.Mock;
import mockit.MockUp;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.From;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.Size;
import net.jqwik.api.lifecycle.BeforeContainer;
import net.jqwik.api.lifecycle.BeforeProperty;
import org.apache.commons.lang3.SerializationUtils;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import org.unigrid.hedgehog.model.crypto.NetworkKey;
import org.unigrid.hedgehog.model.crypto.Signature;

public class PendingSporksTest {
	private static final Instant NOW = Instant.parse("2026-09-25T12:00:00Z");

	private static Signature proposer;
	private static Signature cosigner;

	private final Map<Proposed, GridSpork> signed = new HashMap<>();
	private MintSupply storedLongAgo;
	private Instant now;
	private PendingSporks pendingSporks;

	@SneakyThrows
	@BeforeContainer
	public static void makeKeys() {
		proposer = new Signature();
		cosigner = new Signature();
	}

	@BeforeProperty
	public void before() {
		now = NOW;
		pendingSporks = new PendingSporks(() -> now);

		new MockUp<NetworkKey>() {
			@Mock public static String[] getPublicKeys() {
				return new String[] { proposer.getPublicKey(), cosigner.getPublicKey() };
			}
		};

		storedLongAgo = stored(Duration.ofHours(2));
	}

	private static MintSupply proposal(Duration age, Signature signer) {
		return proposal(new MintSupply(), age, signer);
	}

	@SneakyThrows
	private static MintSupply proposal(MintSupply spork, Duration age, Signature signer) {
		final MintSupply.SporkData data = new MintSupply.SporkData();

		data.setMaxSupply(BigDecimal.TEN);
		spork.setData(data);
		spork.setPreviousData(data.empty());
		spork.setTimeStamp(NOW.minus(age));
		spork.setPreviousTimeStamp(Instant.EPOCH);
		spork.sign(signer.getPrivateKey());
		return spork;
	}

	private static MintSupply proposal(Duration age) {
		return proposal(age, proposer);
	}

	@Example
	public void shouldHoldAFreshProposal() {
		final MintSupply spork = proposal(Duration.ofMinutes(59));

		assertThat(pendingSporks.offer(spork, null), is(true));
		assertThat(pendingSporks.list(), contains(spork));
		assertThat(pendingSporks.find(PendingSporks.digestOf(spork)), is(Optional.of(spork)));
	}

	@Example
	public void shouldRefuseAProposalOlderThanItsLifetime() {
		assertThat(pendingSporks.offer(proposal(Duration.ofMinutes(61)), null), is(false));
	}

	@Example
	public void shouldRefuseAProposalFromBeyondItsLifetimeAhead() {
		assertThat(pendingSporks.offer(proposal(Duration.ofMinutes(-61)), null), is(false));
	}

	@Example
	public void shouldHoldAProposalOfAClockThatIsALittleAhead() {
		assertThat(pendingSporks.offer(proposal(PendingSporks.LEEWAY.negated()), null), is(true));
	}

	/* A key that stamped its proposals far ahead would have them win over every honest one until their time came */
	@Example
	public void shouldRefuseAProposalStampedFurtherAheadThanClocksDrift() {
		final MintSupply ahead = proposal(PendingSporks.LEEWAY.plusSeconds(1).negated());

		assertThat(pendingSporks.offer(ahead, null), is(false));
		assertThat(pendingSporks.offer(proposal(Duration.ZERO, cosigner), null), is(true));
	}

	@Example
	public void shouldDropAProposalOnceItsLifetimeEnds() {
		final MintSupply spork = proposal(Duration.ofMinutes(30));

		pendingSporks.offer(spork, null);
		now = NOW.plus(Duration.ofMinutes(31));

		assertThat(pendingSporks.list(), empty());
		assertThat(pendingSporks.find(PendingSporks.digestOf(spork)), is(Optional.empty()));
	}

	@Example
	public void shouldRefuseTheSameProposalTwice() {
		final MintSupply spork = proposal(Duration.ZERO);

		pendingSporks.offer(spork, null);
		assertThat(pendingSporks.offer(spork, null), is(false));
	}

	@Example
	public void shouldKeepOnlyTheNewestProposalOfAType() {
		final MintSupply older = proposal(Duration.ofMinutes(2));
		final MintSupply newer = proposal(Duration.ofMinutes(1));

		assertThat(pendingSporks.offer(older, null), is(true));
		assertThat(pendingSporks.offer(newer, null), is(true));
		assertThat(pendingSporks.offer(older, null), is(false));
		assertThat(pendingSporks.list(), contains(newer));
	}

	@SneakyThrows
	@Example
	public void shouldRefuseACosignedSpork() {
		final MintSupply spork = proposal(Duration.ZERO);

		spork.cosign(cosigner.getPrivateKey());
		assertThat(pendingSporks.offer(spork, null), is(false));
	}

	@SneakyThrows
	@Example
	public void shouldRefuseAProposalByAnUnknownKey() {
		assertThat(pendingSporks.offer(proposal(Duration.ZERO, new Signature()), null), is(false));
	}

	@SneakyThrows
	@Example
	public void shouldDropAProposalTheStoredSporkSupersedes() {
		final MintSupply stored = proposal(Duration.ZERO);

		pendingSporks.offer(proposal(Duration.ofMinutes(1)), null);
		stored.cosign(cosigner.getPrivateKey());
		pendingSporks.retainProposalsOver(stored);

		assertThat(pendingSporks.list(), empty());
	}

	/* One over nothing, held before a first version was stored, is no proposal over that version, and nothing would
	   co-sign it over it */
	@SneakyThrows
	@Example
	public void shouldKeepAProposalMadeFromTheStoredSporkAndNoOther() {
		final MintSupply stored = proposal(Duration.ofMinutes(2));

		stored.cosign(cosigner.getPrivateKey());

		final GridSpork over = GridSpork.nextVersion(GridSpork.Type.MINT_SUPPLY, stored, Optional.empty());

		over.setTimeStamp(NOW);
		over.sign(proposer.getPrivateKey());
		assertThat(pendingSporks.offer(over, stored), is(true));
		pendingSporks.retainProposalsOver(stored);
		assertThat(pendingSporks.list(), contains(over));

		pendingSporks.remove(GridSpork.Type.MINT_SUPPLY);
		pendingSporks.offer(proposal(Duration.ofMinutes(1)), null);
		pendingSporks.retainProposalsOver(stored);
		assertThat(pendingSporks.list(), empty());
	}

	/* What a node stores: signed by both keys */
	@SneakyThrows
	private static MintSupply stored(Duration age) {
		final MintSupply stored = proposal(age);

		stored.cosign(cosigner.getPrivateKey());
		return stored;
	}

	/* The next version of the stored spork, as a board member proposes a change of it */
	private static GridSpork changeOf(GridSpork stored, Duration age) {
		return changeOf(stored, BigDecimal.ONE, age);
	}

	@SneakyThrows
	private static GridSpork changeOf(GridSpork stored, BigDecimal maxSupply, Duration age) {
		final GridSpork change = GridSpork.nextVersion(GridSpork.Type.MINT_SUPPLY, stored, Optional.empty());

		change.<MintSupply.SporkData>getData().setMaxSupply(maxSupply);
		change.setTimeStamp(NOW.minus(age));
		change.sign(proposer.getPrivateKey());
		return change;
	}

	/* The stored spork moved to a new time, as a board member proposes it again with its data unchanged */
	@SneakyThrows
	private static GridSpork renewalOf(GridSpork stored, Duration age) {
		final GridSpork renewal = SerializationUtils.clone(stored);

		renewal.renew();
		renewal.setTimeStamp(NOW.minus(age));
		renewal.sign(proposer.getPrivateKey());
		return renewal;
	}

	/* A proposal over the stored spork, by the minutes since it was made */
	private record Proposed(boolean isChange, int age) { }

	/* From the oldest that a node holds to the one stamped furthest ahead that it takes */
	@Provide
	public Arbitrary<Proposed> proposed() {
		return Combinators.combine(Arbitraries.of(true, false), Arbitraries.of(-2, -1, 0, 1, 7, 30, 59, 60))
			.as(Proposed::new);
	}

	/* Each proposal is signed once, however often it is offered */
	private GridSpork signed(Proposed proposed) {
		final Duration age = Duration.ofMinutes(proposed.age());

		return signed.computeIfAbsent(proposed, made -> made.isChange() ? changeOf(storedLongAgo, age)
			: renewalOf(storedLongAgo, age));
	}

	private static Proposed newestChangeOrElseNewestRenewal(List<Proposed> offered) {
		final Comparator<Proposed> newest = Comparator.comparingInt(Proposed::age);

		return offered.stream().filter(Proposed::isChange).min(newest)
			.or(() -> offered.stream().min(newest)).orElseThrow();
	}

	/* Nodes hear the same proposals in another order each, and the board co-signs the one that they hold. A renewal has
	   the data of the stored spork, so one that pushed out a change that waits for its co-signature would have the
	   board co-sign the stored data again in its place. The sporks of a type are equal to each other, so the one held
	   is told by its identity. */
	@Property
	public void shouldHoldTheNewestChangeOrElseTheNewestRenewalInWhateverOrderTheyCome(
		@ForAll @Size(min = 1, max = 8) List<@From("proposed") Proposed> offered) {

		final PendingSporks pending = new PendingSporks(() -> NOW);
		GridSpork held = null;

		for (int taken = 1; taken <= offered.size(); taken++) {
			final GridSpork spork = signed(offered.get(taken - 1));
			final GridSpork expected = signed(newestChangeOrElseNewestRenewal(offered.subList(0, taken)));

			assertThat(pending.offer(spork, storedLongAgo), is(expected != held));
			assertThat(pending.list(), contains(sameInstance(expected)));
			held = expected;
		}
	}

	/* Versions that the board co-signed over one head, on nodes that had not heard of each other, from the oldest and
	   the newest proposals that can wait at one time. The network settles only if one takes the place of the other. */
	@Example
	public void shouldSettleOnOneOfTwoVersionsCosignedOverOneHead() {
		final GridSpork change = cosigned(changeOf(storedLongAgo, Duration.ofMinutes(60)));
		final GridSpork renewal = cosigned(renewalOf(storedLongAgo, Duration.ofMinutes(-2)));
		final GridSpork laterChange = cosigned(changeOf(storedLongAgo, BigDecimal.TWO, Duration.ofMinutes(-2)));

		assertThat(change.canReplace(renewal), is(true));
		assertThat(renewal.canReplace(change), is(false));
		assertThat(laterChange.canReplace(change), is(true));
		assertThat(change.canReplace(laterChange), is(false));
	}

	/* A version over the head that a stored one was made from undoes that one unseen, so it takes its place only while
	   both can be of proposals that waited at one time */
	@Example
	public void shouldKeepAVersionAgainstOneOverTheSameHeadThatNeverWaitedBesideIt() {
		final GridSpork change = cosigned(changeOf(storedLongAgo, Duration.ofMinutes(60)));
		final Duration tooLate = Duration.ofMinutes(-2).minusMillis(1);

		assertThat(cosigned(changeOf(storedLongAgo, BigDecimal.TWO, tooLate)).canReplace(change), is(false));
		assertThat(change.canReplace(cosigned(renewalOf(storedLongAgo, tooLate))), is(false));
	}

	@SneakyThrows
	private static GridSpork cosigned(GridSpork version) {
		version.cosign(cosigner.getPrivateKey());
		return version;
	}

	/* A change that no one co-signed within its lifetime waits for nothing, and holds no place against the renewal
	   that a board member proposes then, though the two were made within an hour of each other */
	@Example
	public void shouldHoldARenewalOnceTheChangeThatWaitedIsOutOfItsLifetime() {
		final MintSupply stored = stored(Duration.ofMinutes(30));
		final GridSpork renewal = renewalOf(stored, Duration.ofMinutes(-30));

		assertThat(pendingSporks.offer(changeOf(stored, Duration.ofMinutes(20)), stored), is(true));
		now = NOW.plus(Duration.ofMinutes(41));

		assertThat(pendingSporks.offer(renewal, stored), is(true));
		assertThat(pendingSporks.list(), contains(renewal));
	}

	@Example
	public void shouldNameTheProposalOfAType() {
		final MintSupply spork = proposal(Duration.ZERO);

		pendingSporks.offer(spork, null);

		assertThat(pendingSporks.proposalOf(GridSpork.Type.MINT_SUPPLY), is(Optional.of(spork)));
		assertThat(pendingSporks.proposalOf(GridSpork.Type.MINT_STORAGE), is(Optional.empty()));
	}

	@Example
	public void shouldRemoveAProposalByType() {
		pendingSporks.offer(proposal(Duration.ZERO), null);
		pendingSporks.remove(GridSpork.Type.MINT_SUPPLY);

		assertThat(pendingSporks.list(), empty());
	}

	/* The digest of a proposal is worked out over all of its content, encoded and hashed, and the intake of a proposal
	   from a peer waits for the lock of the proposals on an event loop, so the digests are not worked out under it */
	@Example
	public void shouldFindAProposalByItsDigestWithoutHoldingTheLockOfTheProposals() {
		final AtomicBoolean isFinding = new AtomicBoolean();
		final AtomicBoolean isLocked = new AtomicBoolean();
		final MintSupply spork = proposal(new MintSupply() {
			@Override
			public byte[] getSignable() {
				if (isFinding.get() && Thread.holdsLock(pendingSporks)) {
					isLocked.set(true);
				}

				return super.getSignable();
			}
		}, Duration.ZERO, proposer);

		assertThat(pendingSporks.offer(spork, null), is(true));

		isFinding.set(true);
		assertThat(pendingSporks.find(PendingSporks.digestOf(spork)), is(Optional.of(spork)));
		assertThat(pendingSporks.find("no digest of a proposal held"), is(Optional.empty()));
		assertThat(isLocked.get(), is(false));
	}
}
