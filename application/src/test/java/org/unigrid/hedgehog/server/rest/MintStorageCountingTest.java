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

package org.unigrid.hedgehog.server.rest;

import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import java.math.BigDecimal;
import java.util.List;
import lombok.SneakyThrows;
import net.jqwik.api.Example;
import net.jqwik.api.lifecycle.AfterTry;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import org.unigrid.hedgehog.model.Address;
import org.unigrid.hedgehog.model.crypto.NetworkKey;
import static org.unigrid.hedgehog.model.spork.BoardKeysFixture.buildIn;
import org.unigrid.hedgehog.model.spork.GridSpork.Type;
import org.unigrid.hedgehog.model.spork.MintStorage;
import org.unigrid.hedgehog.model.spork.MintStorage.SporkData.Location;
import org.unigrid.hedgehog.model.spork.PendingSporks;
import org.unigrid.hedgehog.model.spork.SporkDatabase;

/* The mint spork that a node answers with is the one that counts, so a stored spork that a key signed which the board
   switched off since promises nothing. A class of its own, as the keys faked for a drawn signature would hide the
   switch. */
public class MintStorageCountingTest extends BaseRestClientTest {
	private static final String EVM = "0x5aaeb6053f3e94c9b9a09f33669435e7ef1beaed";
	private static final String LIST = "/gridspork/mint-storage";
	private static final int TIME = 1_900_000_000;

	@Inject private PendingSporks pendingSporks;
	@Inject private SporkDatabase sporkDatabase;

	@AfterTry
	public void forget() {
		NetworkKey.reset();
		sporkDatabase.setMintStorage(null);
		pendingSporks.remove(Type.MINT_STORAGE);
	}

	@SneakyThrows
	private Status answerTo(final String path) {
		return Status.fromStatusCode(client.get(path).getStatus());
	}

	@Example
	public void servesNothingOnceAKeyThatSignedTheSporkIsSwitchedOff() {
		buildIn(List.of(PROPOSER, COSIGNER));
		sporkDatabase.setMintStorage(null);

		final Response proposal = propose(Type.MINT_STORAGE, (MintStorage.SporkData data) -> data.getMints()
			.put(new Location(new Address(EVM), TIME), BigDecimal.ONE));
		final String located = LIST + "/" + EVM + "/" + TIME;

		assertThat(Status.fromStatusCode(cosign(proposal).getStatus()), equalTo(Status.OK));
		assertThat(answerTo(LIST), equalTo(Status.OK));
		assertThat(answerTo(located), equalTo(Status.OK));

		NetworkKey.install(NetworkKey.getActiveKeys()
			.after(List.of(COSIGNER.getPublicKey(), STRANGER.getPublicKey())));

		assertThat(answerTo(LIST), equalTo(Status.NO_CONTENT));
		assertThat(answerTo(located), equalTo(Status.NO_CONTENT));
	}
}
