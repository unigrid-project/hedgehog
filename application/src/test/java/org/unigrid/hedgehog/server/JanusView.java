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

package org.unigrid.hedgehog.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.StreamSupport;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.SneakyThrows;
import org.unigrid.hedgehog.client.rest.RestClient;
import org.unigrid.hedgehog.server.rest.RestServer;

/* What the Janus wallet sees of an address when it asks the node it runs beside. A legacy address is asked for at
   /bootstrap/address, which answers nothing (404) for an address that holds nothing. A new (EVM) address holds what
   the mint storage spork promises it: every entry keyed by the address, in either case, and a number, summed, and
   nothing when the sum is not above zero. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JanusView {
	private static final ObjectMapper JSON = new ObjectMapper();

	@SneakyThrows
	public static Optional<BigDecimal> legacy(final RestServer node, final String address) {
		try (RestClient client = clientOf(node); Response answer = client.get("/bootstrap/address/" + address)) {
			if (answer.getStatus() == Status.NOT_FOUND.getStatusCode()) {
				return Optional.empty();
			}

			requireOk(answer);
			return Optional.of(new BigDecimal(JSON.readTree(answer.readEntity(String.class)).get("balance")
				.asText()));
		}
	}

	@SneakyThrows
	public static Optional<BigDecimal> promised(final RestServer node, final String address) {
		try (RestClient client = clientOf(node); Response answer = client.get("/gridspork/mint-storage")) {
			if (answer.getStatus() == Status.NO_CONTENT.getStatusCode()) {
				return Optional.empty();
			}

			requireOk(answer);

			final JsonNode mints = JSON.readTree(answer.readEntity(String.class)).path("data").path("mints");
			final String wanted = address.toLowerCase(Locale.ROOT);
			final BigDecimal owed = StreamSupport.stream(mints.properties().spliterator(), false)
				.filter(mint -> addressOf(mint.getKey()).toLowerCase(Locale.ROOT).equals(wanted))
				.map(Map.Entry::getValue).map(amount -> new BigDecimal(amount.asText()))
				.reduce(BigDecimal.ZERO, BigDecimal::add);

			return Optional.of(owed).filter(amount -> amount.signum() > 0);
		}
	}

	/* The spork keys a mint as "address/number", and only the number can never hold a slash */
	private static String addressOf(final String location) {
		return location.substring(0, location.lastIndexOf('/'));
	}

	private static RestClient clientOf(final RestServer node) {
		return new RestClient(node.getHostName(), node.getPort(), true, node.getToken());
	}

	private static void requireOk(final Response answer) {
		if (answer.getStatus() != Status.OK.getStatusCode()) {
			throw new IllegalStateException("The node answered " + answer.getStatus());
		}
	}
}
