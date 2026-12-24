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

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;

/* Validators that lie at random and together. Their engines are down and their keys are in the hands of one liar who
   has read all that the honest nodes said, whatever the links lost, and reaches every node, however the network is
   split. It signs ballots for different blocks, two blocks for one view, blocks put forward again with a proof that may
   be made up and decisions with whatever precommits there are, gives some nodes the ballots a block still lacks, and
   repeats old words of anybody.

   From time to time it lays siege to a node: that node hears only what the liar passes on, which is meant to make it
   decide alone, and then the liar does what it can to have the others decide on another block. Pure chance hardly ever
   gets that far, and it is what the locks of the engines are there for. */
final class RandomLiars {
	private static final int MOST_MILLIS_BETWEEN_LIES = 100;
	private static final int SIEGE_MILLIS = 5_000;
	private static final int SIEGE_ODDS = 10;
	private static final int VIEWS_AROUND = 3;

	private record Word(int liar, Ballot.Type type, int view, ByteBuffer hash) {
	}

	private final SimulatedNetwork net;
	private final List<SimNode> liars;
	private final List<SimNode> honest;
	private final Random random;
	private final Map<ByteBuffer, Block> blocks = new LinkedHashMap<>();
	private final Set<Proposal> proposals = new LinkedHashSet<>();
	private final Set<Ballot> ballots = new LinkedHashSet<>();
	private final Map<Word, Ballot> signed = new HashMap<>();
	private List<SimNode> free;
	private SimNode besieged;
	private long siegeEnds;
	private boolean decidedAlone;
	private long height;
	private boolean mayBesiege = true;

	RandomLiars(SimulatedNetwork net, Collection<Integer> liars, long seed) {
		this.net = net;
		this.liars = liars.stream().map(net.nodes::get).toList();
		this.honest = net.nodes.stream().filter(node -> !node.crashed && !liars.contains(node.index)).toList();
		this.free = honest;
		this.random = new Random(seed);
	}

	void begin() {
		net.after(1 + random.nextInt(MOST_MILLIS_BETWEEN_LIES), () -> {
			lie();
			begin();
		});
	}

	/* From now on the liar has only its words */
	void endSieges() {
		mayBesiege = false;
		endSiege();
	}

	private void endSiege() {
		if (besieged != null) {
			besieged = null;
			free = honest;
			net.heal();
		}
	}

	private void beginSiege() {
		besieged = any(honest);
		free = honest.stream().filter(node -> node != besieged).toList();
		siegeEnds = net.now() + SIEGE_MILLIS;
		decidedAlone = false;
		net.partition(Set.of(besieged.index));
	}

	private void lie() {
		if (besieged != null && net.now() >= siegeEnds) {
			endSiege();
		} else if (besieged == null && mayBesiege && random.nextInt(SIEGE_ODDS) == 0) {
			beginSiege();
		}

		final SimNode node = any(free);

		overhear(node.engine.height());

		if (besieged != null && besieged.engine.height() == height) {
			deceiveTheBesieged();
		} else if (besieged != null && besieged.engine.height() > height) {
			turnTheOthers(node);
		} else if (height > 0) {
			deceive(node);
		}
	}

	/* The besieged node has decided alone. In a view of its own the liar puts forward another block, a new one or one
	   again, and votes for it. In the other views it votes for no block, so that they pass, and it carries what the
	   others say from one to the other, so that they do soon. */
	private void turnTheOthers(SimNode node) {
		final int view = node.engine.view();

		if (!decidedAlone) {
			decidedAlone = true;
			siegeEnds = net.now() + 2 * SIEGE_MILLIS;
		}

		blocks.remove(ByteBuffer.wrap(besieged.decided.get((int) height - 1).hash()));

		if (proposing(view).isPresent() && proposals.stream().noneMatch(proposal -> proposal.view() == view)) {
			if (random.nextBoolean()) {
				proposeAgain(view);
			} else {
				tellFree(newProposal(node, view, "other"));
			}
		}

		final Block other = proposals.stream().filter(proposal -> proposal.view() == view)
			.map(proposal -> blocks.get(ByteBuffer.wrap(proposal.block().hash()))).filter(Objects::nonNull)
			.findFirst().orElse(null);

		for (final Ballot.Type type : Ballot.Type.values()) {
			liars.forEach(liar -> tellFree(signed(liar, type, view, other)));
		}

		ballots.stream().filter(ballot -> ballot.view() == view).forEach(this::tellFree);
	}

	/* The node hears all there is to hear, with the votes of the liars, and the others get those only as far as they
	   need them to lock */
	private void deceiveTheBesieged() {
		proposals.forEach(proposal -> send(besieged, proposal));
		complete(List.of(besieged));
		lastBlockVotedFor().ifPresent(vote -> {
			final Block block = blocks.get(ByteBuffer.wrap(vote.blockHash()));

			liars.forEach(liar -> tellFree(signed(liar, Ballot.Type.PREVOTE, vote.view(), block)));
		});
	}

	private void deceive(SimNode node) {
		final int view = Math.max(0, node.engine.view() - 1 + random.nextInt(VIEWS_AROUND));

		switch (random.nextInt(10)) {
			case 0, 1, 2 -> complete(free);
			case 3 -> complete(List.of(node));
			case 4 -> tellApart(vote(view), vote(view));
			case 5, 6 -> propose(node, viewOfALiar(view));
			case 7 -> proposeAgain(viewOfALiar(view));
			case 8 -> decide();
			default -> tellApart(any(ballots), any(proposals));
		}
	}

	/* What was said at another height is of no more use, as every message names its height */
	private void overhear(long now) {
		if (now != height) {
			height = now;
			blocks.clear();
			proposals.clear();
			ballots.clear();
			signed.clear();
		}

		honest.stream().filter(node -> node.engine.height() == height).flatMap(node -> node.engine.outbox().stream())
			.forEach(message -> {
				switch (message) {
					case Ballot ballot -> ballots.add(ballot);
					case Proposal proposal -> note(proposal);
					case Decision decision -> remember(decision.block());
				}
			});
	}

	private Proposal note(Proposal proposal) {
		remember(proposal.block());
		proposals.add(proposal);
		return proposal;
	}

	private void remember(Block block) {
		blocks.putIfAbsent(ByteBuffer.wrap(block.hash()), block);
	}

	private Optional<Ballot> lastBlockVotedFor() {
		return ballots.stream().filter(ballot -> blocks.containsKey(ByteBuffer.wrap(ballot.blockHash())))
			.reduce((first, second) -> second.view() >= first.view() ? second : first);
	}

	/* The next view from this one on that one of the liars proposes in */
	private int viewOfALiar(int view) {
		return IntStream.iterate(view, next -> next + 1).filter(next -> proposing(next).isPresent()).findFirst()
			.orElseThrow();
	}

	private Optional<SimNode> proposing(int view) {
		return liars.stream().filter(liar -> liar.app.self.equals(net.validators.proposerAt(height, view)))
			.findFirst();
	}

	/* All ballots there are and can be for the block that was voted for last */
	private void complete(List<SimNode> targets) {
		lastBlockVotedFor().ifPresent(vote -> {
			final Block block = blocks.get(ByteBuffer.wrap(vote.blockHash()));

			for (final Ballot.Type type : Ballot.Type.values()) {
				allFor(type, vote.view(), block)
					.forEach(ballot -> targets.forEach(target -> send(target, ballot)));
			}
		});
	}

	private void tellFree(Message message) {
		free.forEach(node -> send(node, message));
	}

	private Ballot vote(int view) {
		return signed(any(liars), any(List.of(Ballot.Type.values())), view, random.nextInt(4) == 0 ? null
			: any(blocks.values()));
	}

	private Ballot signed(SimNode liar, Ballot.Type type, int view, Block block) {
		final byte[] hash = block == null ? Ballot.NIL : block.hash();

		return signed.computeIfAbsent(new Word(liar.index, type, view, ByteBuffer.wrap(hash)),
			word -> Ballot.signed(type, liar.seed, ConsensusFixtures.CHAIN, height, view, hash));
	}

	private void propose(SimNode node, int view) {
		final Proposal one = newProposal(node, view, "one");

		if (random.nextBoolean()) {
			tellApart(one, newProposal(node, view, "two"));
		} else {
			tellFree(one);
		}
	}

	private Proposal newProposal(SimNode node, int view, String note) {
		final SimNode liar = proposing(view).orElseThrow();
		final Block block = node.app.block(height, view, liar.app.self, 10, note);

		return note(Proposal.signed(liar.seed, ConsensusFixtures.CHAIN, height, view, Proposal.NO_ROUND, block));
	}

	private void proposeAgain(int view) {
		final List<Block> earlier = blocks.values().stream().filter(block -> block.getView() < view).toList();

		if (!earlier.isEmpty()) {
			tellFree(note(again(view, any(earlier))));
		}
	}

	/* With all prevotes there are for the block, which now and then are a quorum and so a proof that holds. Otherwise
	   the proof may be filled up with copies of a ballot, or with ballots that carry the keys of honest validators and
	   the signature of a liar. */
	private Proposal again(int view, Block block) {
		final int round = random.nextBoolean() ? view - 1 : block.getView() + random.nextInt(view - block.getView());
		final List<Ballot> proof = allFor(Ballot.Type.PREVOTE, round, block);
		final Ballot own = proof.get(proof.size() - 1);

		switch (random.nextInt(3)) {
			case 0 -> honest.forEach(node -> proof.add(own));
			case 1 -> honest.forEach(node -> proof.add(new Ballot(own.type(), height, round, own.blockHash(),
				node.app.self, own.signature())));
			default -> { }
		}

		return Proposal.signed(proposing(view).orElseThrow().seed, ConsensusFixtures.CHAIN, height, view, round,
			block, proof.subList(0, Math.min(proof.size(), net.validators.size())));
	}

	private void decide() {
		tellApart(decision(any(blocks.values())), decision(any(blocks.values())));
	}

	private Decision decision(Block block) {
		if (block == null) {
			return null;
		}

		final int view = block.getView() + random.nextInt(VIEWS_AROUND);

		return new Decision(block.toBuilder().certificate(new Certificate(view,
			allFor(Ballot.Type.PRECOMMIT, view, block).stream().map(Ballot::endorsement).toList())).build());
	}

	/* The honest ballots for the block and one of each liar */
	private List<Ballot> allFor(Ballot.Type type, int view, Block block) {
		final byte[] hash = block.hash();
		final List<Ballot> all = new ArrayList<>(ballots.stream().filter(ballot -> ballot.type() == type
			&& ballot.view() == view && Arrays.equals(ballot.blockHash(), hash)).toList());

		liars.forEach(liar -> all.add(signed(liar, type, view, block)));
		return all;
	}

	/* Each node is told one of the two, both, or nothing */
	private void tellApart(Message one, Message other) {
		if (one != null && other != null) {
			free.forEach(node -> {
				final int version = random.nextInt(4);

				if (version % 2 == 0) {
					send(node, one);
				}

				if (version >= 2) {
					send(node, other);
				}
			});
		}
	}

	/* As if it came from the node itself, which no split of the network keeps from it */
	private void send(SimNode to, Message message) {
		net.send(to.index, to.index, message);
	}

	/* Null when there is none */
	private <T> T any(Collection<T> all) {
		return all.isEmpty() ? null : all.stream().skip(random.nextInt(all.size())).findFirst().orElseThrow();
	}
}
