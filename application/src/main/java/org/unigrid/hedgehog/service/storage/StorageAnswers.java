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

package org.unigrid.hedgehog.service.storage;

import java.util.Optional;
import org.unigrid.hedgehog.model.network.packet.DeleteGroup;
import org.unigrid.hedgehog.model.network.packet.FetchFragment;
import org.unigrid.hedgehog.model.network.packet.FragmentReply;
import org.unigrid.hedgehog.model.network.packet.FragmentStatus;
import org.unigrid.hedgehog.model.network.packet.HasFragment;
import org.unigrid.hedgehog.model.network.packet.StorageAck;
import org.unigrid.hedgehog.model.network.packet.StoreFragment;
import org.unigrid.hedgehog.model.storage.StorageStatus;

/* What a keeper answers to each storage request, the same to a peer and to the node that it belongs to */
public final class StorageAnswers {
	private StorageAnswers() {
		/* Static helpers only */
	}

	public static StorageAck store(FragmentKeeper keeper, StoreFragment request) {
		return StorageAck.builder().requestId(request.getRequestId()).status(keeper.store(request.getFragment()))
			.build();
	}

	public static FragmentReply fetch(FragmentKeeper keeper, FetchFragment request) {
		final Optional<byte[]> fragment = keeper.fetch(request.getGroupId());

		return FragmentReply.builder().requestId(request.getRequestId())
			.status(fragment.isPresent() ? StorageStatus.OK : StorageStatus.NOT_FOUND)
			.fragment(fragment.orElse(new byte[0])).build();
	}

	public static FragmentStatus has(FragmentKeeper keeper, HasFragment request) {
		return FragmentStatus.builder().requestId(request.getRequestId())
			.entries(keeper.census(request.getGroupIds())).build();
	}

	public static StorageAck delete(FragmentKeeper keeper, DeleteGroup request) {
		return StorageAck.builder().requestId(request.getRequestId()).status(keeper.delete(request.getGroupId(),
			request.getPublicKey(), request.getTimestamp(), request.getSignature())).build();
	}
}
