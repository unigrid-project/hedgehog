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

package org.unigrid.hedgehog.jqwik;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.SneakyThrows;
import org.slf4j.LoggerFactory;

/* What a class logs while an action runs */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Logged {
	@SneakyThrows
	public static List<ILoggingEvent> loggedWhile(Class<?> source, Expect.Action action) {
		/* The module descriptor reads logback-classic only, so the in-memory appender of
		   logback-core is out of reach */
		Logged.class.getModule().addReads(ModuleLayer.boot().findModule("ch.qos.logback.core").orElseThrow());

		final Logger logger = (Logger) LoggerFactory.getLogger(source);
		final ListAppender<ILoggingEvent> appender = new ListAppender<>();

		appender.start();
		logger.addAppender(appender);

		try {
			action.run();
		} finally {
			logger.detachAppender(appender);
		}

		/* The appender takes events under its own lock, which a thread that the action started may still hold */
		synchronized (appender) {
			return List.copyOf(appender.list);
		}
	}

	public static List<ILoggingEvent> warningsWhile(Class<?> source, Expect.Action action) {
		return loggedWhile(source, action).stream().filter(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
			.toList();
	}
}
