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

import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.unigrid.hedgehog.model.gridnode.Gridnode;
import org.unigrid.hedgehog.model.network.packet.FragmentReply;
import org.unigrid.hedgehog.model.network.packet.FragmentStatus;
import org.unigrid.hedgehog.model.network.packet.StorageAck;
import org.unigrid.hedgehog.model.storage.GroupId;

public interface FragmentTransport {
	/* Whether a request to it can go out now, not whether it will be answered */
	boolean reaches(Gridnode target);

	CompletableFuture<StorageAck> store(Gridnode target, byte[] fragment);

	CompletableFuture<FragmentReply> fetch(Gridnode target, GroupId groupId);

	CompletableFuture<FragmentStatus> has(Gridnode target, List<GroupId> groupIds);

	CompletableFuture<StorageAck> delete(Gridnode target, GroupId groupId, byte[] publicKey, long timestamp,
		byte[] signature);
}
