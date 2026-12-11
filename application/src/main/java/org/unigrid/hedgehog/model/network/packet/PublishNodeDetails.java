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

package org.unigrid.hedgehog.model.network.packet;

import java.io.Serializable;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.unigrid.hedgehog.model.network.Packet;

/* What a node says about itself when asked: its release and the protocols it offers */
@Data
@Builder
@AllArgsConstructor
@EqualsAndHashCode(callSuper = false)
public class PublishNodeDetails extends Packet implements Serializable {
	public static final int MAX_TEXT_LENGTH = 64;
	public static final int MAX_PROTOCOLS = 16;

	private String version;
	@Builder.Default private List<String> protocols = List.of();

	public PublishNodeDetails() {
		setType(Type.PUBLISH_NODE_DETAILS);
		protocols = List.of();
	}
}
