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

import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Objects;
import java.util.Optional;
import org.unigrid.hedgehog.model.Address;
import org.unigrid.hedgehog.model.cdi.CDIBridgeInject;
import org.unigrid.hedgehog.model.cdi.CDIBridgeResource;
import org.unigrid.hedgehog.model.spork.GridSpork;
import org.unigrid.hedgehog.model.spork.SporkDatabase;
import org.unigrid.hedgehog.model.spork.VestingStorage;
import org.unigrid.hedgehog.model.spork.VestingStorage.SporkData.Vesting;

@Path("/gridspork")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class VestingStorageResource extends CDIBridgeResource {
	@CDIBridgeInject
	private SporkDatabase sporkDatabase;

	@Path("/vesting-storage") @GET
	public Response list() {
		return counted().map(spork -> Response.ok().entity(spork).build())
			.orElseGet(() -> Response.noContent().build());
	}

	/* The spork that counts: one that a key signed which the board switched off since promises nothing */
	private Optional<VestingStorage> counted() {
		return Optional.ofNullable((VestingStorage) sporkDatabase.counting(GridSpork.Type.VESTING_STORAGE));
	}

	@Path("/vesting-storage/{address}") @GET
	public Response get(@NotNull @PathParam("address") String address) {
		final Optional<VestingStorage> spork = counted();

		if (spork.isEmpty()) {
			return Response.noContent().build();
		}

		final VestingStorage.SporkData data = spork.get().getData();
		final Vesting vesting = data.getVestingAddresses().get(Address.builder().wif(address).build());

		if (Objects.isNull(vesting)) {
			return Response.status(Response.Status.NOT_FOUND).build();
		}

		return Response.ok().entity(vesting).build();
	}
}
