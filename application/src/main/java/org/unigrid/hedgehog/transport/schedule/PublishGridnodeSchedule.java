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

package org.unigrid.hedgehog.transport.schedule;

import io.netty.channel.Channel;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.extern.slf4j.Slf4j;
import org.unigrid.hedgehog.model.cdi.CDIUtil;
import org.unigrid.hedgehog.model.network.GridnodeAnnouncer;
import org.unigrid.hedgehog.model.gridnode.GridnodeSignature;
import org.unigrid.hedgehog.model.network.Topology;
import org.unigrid.hedgehog.model.network.packet.PublishGridnode;

@Data
@Slf4j
@EqualsAndHashCode(callSuper = false)
public class PublishGridnodeSchedule extends AbstractSchedule implements Schedulable {
	public PublishGridnodeSchedule() {
		super(PublishGridnode.DISTRIBUTION_FREQUENCY_MINUTES, TimeUnit.MINUTES, true);
		log.atDebug().log("Init");
	}

	/* Sending on creation hands a new link the whole list at once; the period repairs floods that were missed. A stream
	   that takes no more is left out until a later run, but the own entry is kept fresh for the others all the same. */
	@Override
	public Consumer<Channel> getConsumer() {
		return channel -> {
			CDIUtil.resolveAndRun(GridnodeAnnouncer.class, GridnodeAnnouncer::refresh);

			if (channel.isWritable()) {
				CDIUtil.resolveAndRun(Topology.class, topology -> publish(topology, channel));
			}
		};
	}

	private static void publish(Topology topology, Channel channel) {
		final long now = System.currentTimeMillis();

		topology.cloneGridnode().stream().filter(gridnode -> GridnodeSignature.isFresh(gridnode, now))
			.forEach(gridnode -> {
				log.atTrace().log("Sending gridnode");
				channel.writeAndFlush(PublishGridnode.builder().gridnode(gridnode).build());
			});
	}
}
