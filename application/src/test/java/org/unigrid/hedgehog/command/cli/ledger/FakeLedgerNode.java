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

package org.unigrid.hedgehog.command.cli.ledger;

import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Response;
import java.util.HexFormat;
import java.util.List;
import org.unigrid.hedgehog.command.util.RestCommandFixture;
import org.unigrid.hedgehog.command.util.RestCommandFixture.Exchange;
import org.unigrid.hedgehog.command.util.RestCommandFixture.Request;
import org.unigrid.hedgehog.ledger.Transaction;
import org.unigrid.hedgehog.ledger.WireCodec;
import org.unigrid.hedgehog.server.rest.entity.LedgerSubmission;
import org.unigrid.hedgehog.server.rest.entity.LedgerSubmitted;

/* One canned answer for each route a ledger command asks, so a test sees what was sent and whether the
   connection was opened and closed */
final class FakeLedgerNode {
	static final String LOCAL = RestCommandFixture.HOST;
	private static final String POSTED = "the id of the transaction that is posted";

	private final Response info;
	private final Response account;
	private final Response submitted;
	private final Exchange exchange;

	FakeLedgerNode(Response info, Response account, Response submitted) {
		this(LOCAL, info, account, submitted);
	}

	FakeLedgerNode(String host, Response info, Response account, Response submitted) {
		this.info = info;
		this.account = account;
		this.submitted = submitted;
		this.exchange = RestCommandFixture.openLedger(host, this::answer);
	}

	private Response answer(Request request) {
		return switch (request.location()) {
			case "/ledger" -> info;
			case "/ledger/transaction" -> named(request.entity().orElseThrow());
			default -> account;
		};
	}

	/* A node that takes a transaction names it by its id, which is what makes the acceptance one of this transaction */
	private Response named(Entity<?> entity) {
		if (submitted.getEntity() instanceof LedgerSubmitted answer && answer.accepted() && POSTED.equals(answer.id())) {
			final Transaction posted = WireCodec.decodeTransaction(
				HexFormat.of().parseHex(((LedgerSubmission) entity.getEntity()).transaction()));

			return Response.accepted(new LedgerSubmitted(true, HexFormat.of().formatHex(posted.id()), null)).build();
		}

		return submitted;
	}

	/* The acceptance of whatever transaction is posted */
	static Response accepted() {
		return accepted(POSTED);
	}

	static Response accepted(String id) {
		return Response.accepted(new LedgerSubmitted(true, id, null)).build();
	}

	List<Request> requests() {
		return exchange.requests();
	}

	boolean connected() {
		return exchange.connected();
	}

	boolean closed() {
		return exchange.closed();
	}
}
