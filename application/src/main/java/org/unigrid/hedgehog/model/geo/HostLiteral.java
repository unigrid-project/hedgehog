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

package org.unigrid.hedgehog.model.geo;

import java.net.InetAddress;
import java.util.Optional;

/* The IP literal in the host part of a host name with or without its port. A name is never resolved: its lookup
   would tell a resolver which gridnodes this node weighs. */
public final class HostLiteral {
	private HostLiteral() { }

	public static Optional<InetAddress> of(String hostName) {
		return hostOf(hostName).flatMap(HostLiteral::literal);
	}

	/* An IPv6 literal with a port is in brackets, which are no part of it */
	private static Optional<String> hostOf(String hostName) {
		/* The host is what follows an at sign, whatever address stands before it */
		if (hostName == null || hostName.indexOf('@') >= 0) {
			return Optional.empty();
		}

		if (hostName.startsWith("[")) {
			final int end = hostName.indexOf(']');

			return end < 0 ? Optional.empty() : Optional.of(hostName.substring(1, end));
		}

		final int port = hostName.lastIndexOf(':');

		return Optional.of(port < 0 ? hostName : hostName.substring(0, port));
	}

	private static Optional<InetAddress> literal(String host) {
		try {
			return Optional.of(InetAddress.ofLiteral(host));
		} catch (IllegalArgumentException ex) {
			return Optional.empty();
		}
	}
}
