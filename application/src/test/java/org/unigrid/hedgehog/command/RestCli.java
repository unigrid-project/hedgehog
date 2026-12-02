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

package org.unigrid.hedgehog.command;

import java.lang.reflect.Field;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.SneakyThrows;
import mockit.Delegate;
import mockit.Expectations;
import org.unigrid.hedgehog.model.option.RestOptions;
import org.unigrid.hedgehog.server.rest.RestServer;
import picocli.CommandLine;

/* A command of `cli` as a person runs it, against the real REST server of one node of a test network. The options
   are mocked in the base of the network tests, so their getters answer what the servers were set up with. They read
   the fields instead, where picocli puts what the line says. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class RestCli {
	public static HedgehogCli.Result run(final Supplier<CommandLine> line, final RestServer node,
		final String... command) {

		readTheLine();

		/* A token may begin with a dash, which would read as an option of its own after a space */
		return HedgehogCli.run(line, Stream.concat(Stream.of("cli", "-R", node.getHostName(), "-r",
			String.valueOf(node.getPort()), "--resttoken=" + node.getToken()), Stream.of(command))
			.toArray(String[]::new));
	}

	private static void readTheLine() {
		new Expectations() {{
			RestOptions.getHost(); minTimes = 0; result = fieldOf("host");
			RestOptions.getPort(); minTimes = 0; result = fieldOf("port");
			RestOptions.getToken(); minTimes = 0; result = fieldOf("token");
		}};
	}

	private static Delegate<Object> fieldOf(final String name) {
		return new Delegate<Object>() {
			@SneakyThrows
			Object read() {
				final Field field = RestOptions.class.getDeclaredField(name);

				field.setAccessible(true);
				return field.get(null);
			}
		};
	}
}
