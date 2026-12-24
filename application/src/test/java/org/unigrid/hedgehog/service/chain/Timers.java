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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Delayed;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/* Runs the deadlines the tunnel sets when a test moves the time on, and never by itself */
final class Timers extends ScheduledThreadPoolExecutor {
	final List<Timer> set = new ArrayList<>();
	private long now;

	Timers() {
		super(1);
	}

	@Override
	public ScheduledFuture<?> schedule(final Runnable command, final long delay, final TimeUnit unit) {
		final Timer timer = new Timer(command, now + unit.toMillis(delay));

		set.add(timer);
		return timer;
	}

	void advance(final long millis) {
		now += millis;
		List.copyOf(set).stream().filter(timer -> timer.due <= now).forEach(Timer::run);
	}

	Timer only() {
		assertThat(set.size(), is(1));
		return set.get(0);
	}

	/* A cancelled timer does not run, as in a real scheduler, unless a test runs its command as one that had
	   started before the cancel */
	static final class Timer extends FutureTask<Void> implements ScheduledFuture<Void> {
		final Runnable command;
		private final long due;

		Timer(final Runnable command, final long due) {
			super(command, null);
			this.command = command;
			this.due = due;
		}

		@Override
		public long getDelay(final TimeUnit unit) {
			return unit.convert(due, TimeUnit.MILLISECONDS);
		}

		@Override
		public int compareTo(final Delayed other) {
			return Long.compare(getDelay(TimeUnit.MILLISECONDS), other.getDelay(TimeUnit.MILLISECONDS));
		}
	}
}
