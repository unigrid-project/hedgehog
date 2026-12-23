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

package org.unigrid.hedgehog.server.socks;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import lombok.Getter;
import org.unigrid.hedgehog.proxy.session.SocksAddress;
import org.unigrid.hedgehog.proxy.socks.AssociationListener;
import org.unigrid.hedgehog.proxy.socks.AssociationStream;
import org.unigrid.hedgehog.proxy.socks.Tunnel;
import org.unigrid.hedgehog.proxy.socks.TunnelFailure;
import org.unigrid.hedgehog.proxy.socks.TunnelListener;
import org.unigrid.hedgehog.proxy.socks.TunnelStream;

/* Allows no stream, and keeps the country each was asked for in */
@Getter
final class RefusingTunnel implements Tunnel, TunnelStream {
	private final List<Optional<String>> asked = new CopyOnWriteArrayList<>();

	@Override
	public TunnelStream open(SocksAddress destination, Optional<String> country, TunnelListener listener) {
		asked.add(country);
		listener.failed(TunnelFailure.NOT_ALLOWED);
		return this;
	}

	@Override
	public AssociationStream associate(Optional<String> country, AssociationListener listener) {
		throw new UnsupportedOperationException("No test asks for an association");
	}

	@Override
	public void write(byte[] bytes) {
		/* Nothing was opened to write to */
	}

	@Override
	public boolean isWritable() {
		return false;
	}

	@Override
	public void setReadable(boolean readable) {
		/* Nothing will ever arrive */
	}

	@Override
	public void close() {
		/* Nothing was opened */
	}
}
