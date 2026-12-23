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

package org.unigrid.hedgehog.service.chain;

import io.netty.channel.Channel;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class OpenStreams {
	/* The open streams to the members, in their order, each with its member. A stream that is not open is none: its
	   close has run or is running. */
	static Map<Channel, String> to(final List<String> members, final Function<String, Optional<Channel>> lookup) {
		final Map<Channel, String> streams = new LinkedHashMap<>();

		members.forEach(member -> streamTo(member, lookup).filter(Channel::isActive)
			.ifPresent(stream -> streams.putIfAbsent(stream, member)));
		return streams;
	}

	/* A broken lookup leaves that member without a stream, not every member, and whoever asked must not fail for it.
	   Only the class of the failure is logged, as its message may name an address. */
	private static Optional<Channel> streamTo(final String member, final Function<String, Optional<Channel>> lookup) {
		try {
			return Objects.requireNonNullElse(lookup.apply(member), Optional.empty());
		} catch (RuntimeException ex) {
			log.warn("The lookup of a member stream failed with {}", ex.getClass().getName());
			return Optional.empty();
		}
	}
}
