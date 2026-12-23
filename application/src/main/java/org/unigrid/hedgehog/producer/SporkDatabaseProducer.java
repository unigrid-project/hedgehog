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

package org.unigrid.hedgehog.producer;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.unigrid.hedgehog.common.model.ApplicationDirectory;
import org.unigrid.hedgehog.model.network.packet.PublishSpork;
import org.unigrid.hedgehog.model.spork.BoardKeys;
import org.unigrid.hedgehog.model.spork.BoardKeysAuthority;
import org.unigrid.hedgehog.model.spork.GridSpork;
import org.unigrid.hedgehog.model.spork.PendingSporks;
import org.unigrid.hedgehog.model.spork.SporkDatabase;
import org.unigrid.hedgehog.model.util.AtomicFile;

@Slf4j
@ApplicationScoped
public class SporkDatabaseProducer {
	@Inject private ApplicationDirectory applicationDirectory;
	private AtomicReference<SporkDatabase> sporkDatabase = new AtomicReference<>(null);
	private byte[] lastWritten;

	/* The saves take turns on a lock of their own, as the save of a stop does not wait for the timer. Every lookup of
	   the database takes the lock of the producer, on the threads that read the network, and would wait for the
	   disk with a save that held it. */
	private final Object saving = new Object();

	private final ScheduledExecutorService saver = Executors.newSingleThreadScheduledExecutor(task -> {
		final Thread thread = new Thread(task, "spork-database-saver");

		thread.setDaemon(true);
		return thread;
	});

	private Path path() {
		return applicationDirectory.getUserDataDir().resolve(SporkDatabase.SPORK_DB_FILE);
	}

	/* The database is saved by one timer of its own, as often as sporks are sent, and not by every stream that sends
	   them: that would be a write to disk for each peer, on the threads that read the network */
	@Produces
	private synchronized SporkDatabase produce() {
		if (Objects.isNull(sporkDatabase.get())) {
			sporkDatabase.set(loaded(path()));
			saver.scheduleWithFixedDelay(this::save, PublishSpork.DISTRIBUTION_FREQUENCY_MINUTES,
				PublishSpork.DISTRIBUTION_FREQUENCY_MINUTES, TimeUnit.MINUTES);
		}

		return sporkDatabase.get();
	}

	/* A database that cannot be read is moved aside before the node starts with an empty one, as the next save
	   would write over it, and what it held is the operator's to look at and the network's to send again. A class
	   that the file names can refuse what it reads with a runtime exception, such as an Instant that is given seconds
	   it cannot hold, which the stream passes on as it is, so any such failure is a file that cannot be read. The chain
	   that the release ships is gone by before anything of the file is judged. The files of a save that did not finish
	   when its process died are removed first: the node holds the lock of its database, so no import writes one. */
	private SporkDatabase loaded(Path path) {
		BoardKeysAuthority.installTheRelease();

		try {
			Files.createDirectories(applicationDirectory.getUserDataDir());
			AtomicFile.removeAbandoned(path);
			return Files.exists(path) ? signedByTheBoard(SporkDatabase.load(path), path)
				: SporkDatabase.builder().build();

		} catch (IOException | RuntimeException ex) {
			log.atWarn().addArgument(path).addArgument(movedAside(path)).addArgument(ex.getMessage())
				.log("The spork database {} cannot be read, it is kept as {} and the node starts with an "
					+ "empty one: {}");
			log.atTrace().log(() -> ex.toString());
			return SporkDatabase.builder().build();
		}
	}

	/* A node hands out what it holds as what the network took, so of its own file it keeps only what board keys
	   signed: a tampered or stale file injects nothing, and the versions the board signed come from the peers as first
	   versions. The board keys of the file come first, as the other sporks are judged by the keys they make active,
	   and a spork that keys signed which they switched off is kept, counting for nothing. The next save writes only
	   what the node keeps, so the file as it was is copied aside first, as it is what the board signs again with util
	   spork-db sign. */
	private static SporkDatabase signedByTheBoard(SporkDatabase database, Path path) {
		final Instant now = Instant.now();

		Optional.ofNullable(database.getBoardKeys()).filter(GridSpork::isTakenByTheNetwork)
			.filter(boardKeys -> !PendingSporks.isAheadOf(now, boardKeys))
			.ifPresent(BoardKeysAuthority::install);

		final List<GridSpork.Type> leftOut = GridSpork.Type.defined().stream()
			.filter(type -> isLeftOut(database, type, now)).toList();

		if (!leftOut.isEmpty()) {
			final String copy = keptAside(path);

			leftOut.forEach(type -> {
				logLeftOut(database, type, now, copy);
				database.clear(type);
			});
		}

		return database;
	}

	private static String keptAside(Path path) {
		final Path copy = path.resolveSibling(path.getFileName() + ".unsigned-" + Instant.now().getEpochSecond());

		try {
			return Files.copy(path, copy).toString();
		} catch (IOException ex) {
			log.atWarn().addArgument(path).addArgument(ex.getMessage()).log("Could not copy {} aside: {}");
			return "no copy";
		}
	}

	/* A spork that this node stored, stamped ahead of its clock, is more likely a clock of this machine that is
	   behind than a forgery, and the node then refuses every honest version too, so that is said where an operator
	   looks */
	private static void logLeftOut(SporkDatabase database, GridSpork.Type type, Instant now, String copy) {
		final GridSpork spork = database.get(type);

		if (!database.holdsAnotherSporkIn(type) && PendingSporks.isAheadOf(now, spork)) {
			log.atError().addArgument(type).addArgument(spork.getTimeStamp()).addArgument(now).addArgument(copy)
				.log("The stored {} spork is stamped at {}, further ahead of the clock of this machine,"
					+ " {}, than clocks drift apart: the clock of this machine may be behind. The"
					+ " spork is left out, and the file as it was is kept as {}");
			return;
		}

		log.atWarn().addArgument(type).addArgument(reasonOf(database, type, now)).addArgument(copy)
			.log("The stored {} spork is left out: {}. The file as it was is kept as {}");
	}

	/* A spork stamped further ahead than clocks drift apart would hold off every version the board makes until its
	   time came, as one from a peer would */
	private static boolean isLeftOut(SporkDatabase database, GridSpork.Type type, Instant now) {
		final GridSpork spork = database.get(type);

		return database.holdsAnotherSporkIn(type) || Objects.nonNull(spork)
			&& (!spork.wasTakenByTheNetwork() || PendingSporks.isAheadOf(now, spork));
	}

	private static String reasonOf(SporkDatabase database, GridSpork.Type type, Instant now) {
		final GridSpork spork = database.get(type);

		if (database.holdsAnotherSporkIn(type)) {
			return "it sits in the slot of another type";
		}

		if (PendingSporks.isAheadOf(now, spork)) {
			return "it is stamped at " + spork.getTimeStamp() + ", further ahead of the clock than clocks drift"
				+ " apart";
		}

		if (!spork.isWithinBounds()) {
			return "it holds an amount beyond the bounds of the wire";
		}

		return spork instanceof BoardKeys boardKeys && boardKeys.chainKeys().isEmpty()
			? "its chain of board keys does not hold from the root of this node, through the chain that its"
			+ " release ships" : signingOf(spork);
	}

	private static String signingOf(GridSpork spork) {
		try {
			return spork.isDoublySigned() ? "its signature log is not one that board keys signed"
				: "two different board keys did not sign it";
		} catch (RuntimeException ex) {
			return "it cannot be encoded to check its signatures: " + ex.getMessage();
		}
	}

	private static String movedAside(Path path) {
		final Path aside = path.resolveSibling(path.getFileName() + ".unreadable-" + Instant.now().getEpochSecond());

		try {
			return Files.move(path, aside).toString();
		} catch (IOException ex) {
			log.atWarn().addArgument(path).addArgument(ex.getMessage()).log("Could not move {} aside: {}");
			return path.toString();
		}
	}

	/* The timer runs whether or not a spork came in, and a write forces the whole file to the disk, so a database
	   that is what the last save wrote is left as it is, unless its file is gone */
	private void save() {
		synchronized (saving) {
			try {
				Files.createDirectories(applicationDirectory.getUserDataDir());

				final byte[] content = SporkDatabase.serialize(sporkDatabase.get());
				final byte[] digest = DigestUtils.sha256(content);

				if (!Arrays.equals(digest, lastWritten) || Files.notExists(path())) {
					SporkDatabase.persist(path(), content);
					lastWritten = digest;
				}

			} catch (Exception ex) {
				log.atWarn().log("Saving of spork database failed: {}", ex.getMessage());
				log.atTrace().log(() -> ex.toString());
			}
		}
	}

	@PreDestroy
	private void destroy() {
		saver.shutdownNow();

		if (Objects.nonNull(sporkDatabase.get())) {
			save();
		}
	}
}
