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

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.unigrid.hedgehog.model.bootstrap.ChainHeight;
import org.unigrid.hedgehog.model.bootstrap.AddressBalance;
import org.unigrid.hedgehog.model.bootstrap.AddressTransaction;
import org.unigrid.hedgehog.model.bootstrap.BootstrapSnapshot;
import org.unigrid.hedgehog.model.bootstrap.EvmText;
import org.unigrid.hedgehog.model.bootstrap.Holder;
import org.unigrid.hedgehog.model.bootstrap.PendingMints;
import org.unigrid.hedgehog.model.bootstrap.SnapshotReader;
import org.unigrid.hedgehog.model.cdi.CDIBridgeInject;
import org.unigrid.hedgehog.model.cdi.CDIBridgeResource;
import org.unigrid.hedgehog.model.spork.GridSpork;
import org.unigrid.hedgehog.model.spork.LegacyWhiteList;
import org.unigrid.hedgehog.model.spork.MintStorage;
import org.unigrid.hedgehog.model.spork.SporkDatabase;

@Slf4j
@Path("/bootstrap")
@Produces(MediaType.APPLICATION_JSON)
public class BootstrapResource extends CDIBridgeResource {
	private static final int MAXIMUM_PAGE_SIZE = 1000;

	/* A whole legacy whitelist fits in one request, at well under the limit on a request's body */
	private static final int MAXIMUM_ADDRESSES = LegacyWhiteList.SporkData.MAX_ENTRIES;
	private static final String DEFAULT_OFFSET = "0";
	private static final String DEFAULT_PAGE_SIZE = "100";

	@CDIBridgeInject
	private BootstrapSnapshot snapshot;

	@CDIBridgeInject
	private SporkDatabase sporkDatabase;

	@CDIBridgeInject
	private ChainHeight chainHeight;

	@GET
	public Response info() {
		final Optional<SnapshotReader> reader = snapshot.getReader();

		if (reader.isEmpty()) {
			return unavailable();
		}

		return Response.ok().entity(reader.get().getInfo()).build();
	}

	@Path("/address/{address}") @GET
	public Response balance(@NotNull @PathParam("address") String address) {
		final Optional<SnapshotReader> reader = snapshot.getReader();

		if (reader.isEmpty()) {
			return unavailable();
		}

		try {
			/* The snapshot holds nothing for an EVM address, which the old chain did not have */
			final Optional<String> evm = EvmText.typed(address);
			final Optional<AddressBalance> balance = evm.isPresent() ? Optional.empty()
				: reader.get().balanceOf(address);
			final BigDecimal pending = PendingMints.amountFor(evm.orElse(address),
				(MintStorage) sporkDatabase.counting(GridSpork.Type.MINT_STORAGE),
				chainHeight.current().orElseThrow()
			);

			if (balance.isEmpty() && pending.signum() == 0) {
				return Response.status(Response.Status.NOT_FOUND).build();
			}

			final AddressBalance found = balance.orElseGet(() -> AddressBalance.builder().address(address)
				.balance(BigDecimal.ZERO).build());

			found.setBalance(found.getBalance().add(pending));
			return Response.ok().entity(found).build();

		} catch (IllegalArgumentException ex) {
			return malformed(address, ex);
		}
	}

	/**
	 * Many addresses in one request, each answered by the lookup of one address, so that a client checking a list needs
	 * one request rather than one per address and both answer alike. An address that lookup does not find is left out;
	 * a malformed or missing address, or more than the cap, is a malformed request (400). An address asked for twice,
	 * in whatever spelling, is answered once, so that a client that adds the answers up counts nothing twice.
	 */
	@Path("/addresses") @POST
	@Consumes(MediaType.APPLICATION_JSON)
	public Response balances(@NotNull @Size(max = MAXIMUM_ADDRESSES) List<@NotNull String> addresses) {
		if (snapshot.getReader().isEmpty()) {
			return unavailable();
		}

		final List<AddressBalance> found = new ArrayList<>();
		final Set<String> asked = new HashSet<>();

		for (final String address : addresses) {
			if (!asked.add(EvmText.typed(address).orElse(address))) {
				continue;
			}

			final Response answer = balance(address);

			if (answer.getStatus() == Response.Status.OK.getStatusCode()) {
				found.add((AddressBalance) answer.getEntity());
			} else if (answer.getStatus() != Response.Status.NOT_FOUND.getStatusCode()) {
				return answer;
			}
		}

		return Response.ok().entity(found).build();
	}

	@Path("/address/{address}/transactions") @GET
	public Response transactions(@NotNull @PathParam("address") String address,
		@QueryParam("offset") @DefaultValue(DEFAULT_OFFSET) int offset,
		@QueryParam("limit") @DefaultValue(DEFAULT_PAGE_SIZE) int limit) {

		final Optional<SnapshotReader> reader = snapshot.getReader();

		if (reader.isEmpty()) {
			return unavailable();
		}

		try {
			final List<AddressTransaction> transactions = reader.get().transactionsOf(address,
				offset, Math.min(MAXIMUM_PAGE_SIZE, Math.max(0, limit)));

			return Response.ok().entity(transactions).build();

		} catch (IllegalArgumentException ex) {
			return malformed(address, ex);
		}
	}

	/**
	 * By place rather than by address, so that the snapshot can be walked without knowing its addresses first. The
	 * balance leaves out pending mints, as it is what the snapshot holds. A negative index is a malformed request
	 * (400), one past the end has no holder (404).
	 */
	@Path("/holders/{index}") @GET
	public Response holder(@PathParam("index") @Min(0) int index) {
		final Optional<SnapshotReader> reader = snapshot.getReader();

		if (reader.isEmpty()) {
			return unavailable();
		}

		return reader.get().holderAt(index).map(holder -> Response.ok().entity(holder).build())
			.orElseGet(() -> Response.status(Response.Status.NOT_FOUND).build());
	}

	/** Paged like the history of an address, so that a client walks both the same way. */
	@Path("/holders") @GET
	public Response holders(@QueryParam("offset") @DefaultValue(DEFAULT_OFFSET) @Min(0) int offset,
		@QueryParam("limit") @DefaultValue(DEFAULT_PAGE_SIZE) int limit) {

		final Optional<SnapshotReader> reader = snapshot.getReader();

		if (reader.isEmpty()) {
			return unavailable();
		}

		final List<Holder> holders = reader.get().holders(offset, Math.min(MAXIMUM_PAGE_SIZE, Math.max(0, limit)));

		return Response.ok().entity(holders).build();
	}

	private Response malformed(String address, IllegalArgumentException ex) {
		log.atDebug().log("Rejected the address {}: {}", address, ex.getMessage());
		return Response.status(Response.Status.BAD_REQUEST).build();
	}

	private Response unavailable() {
		log.atDebug().log("No legacy chain snapshot at {}", snapshot.getPath());
		return Response.status(Response.Status.SERVICE_UNAVAILABLE).build();
	}
}
