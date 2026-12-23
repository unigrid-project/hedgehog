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

import jakarta.annotation.Priority;
import java.io.File;
import net.jqwik.api.Example;
import org.jboss.weld.environment.deployment.discovery.BeanArchiveBuilder;
import org.jboss.weld.environment.deployment.discovery.BeanArchiveHandler;
import org.jboss.weld.environment.deployment.discovery.jandex.Jandex;
import org.jboss.weld.environment.deployment.discovery.jandex.JandexFileSystemBeanArchiveHandler;
import org.unigrid.hedgehog.model.Network;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

public class OnceIndexedHandlerTest {
	private static final String CLASSES = new File(Network.class.getProtectionDomain().getCodeSource().getLocation()
		.getPath()).getPath();

	private final BeanArchiveHandler handler = new OnceIndexedHandler();

	private static Object indexOf(BeanArchiveBuilder archive) {
		return archive.getAttribute(Jandex.INDEX_ATTRIBUTE_NAME);
	}

	@Example
	public void shouldFindTheClassesThatWeldFindsItself() {
		assertThat(handler.handle(CLASSES).getClasses(),
			is(new JandexFileSystemBeanArchiveHandler().handle(CLASSES).getClasses()));
	}

	@Example
	public void shouldIndexADirectoryOnlyOnce() {
		assertThat(indexOf(handler.handle(CLASSES)), is(notNullValue()));
		assertThat(indexOf(new OnceIndexedHandler().handle(CLASSES)), is(sameInstance(indexOf(handler.handle(CLASSES)))));
	}

	/* Weld takes the classes that it leaves out of a container from the builder */
	@Example
	public void shouldNotLetOneContainerTakeClassesFromTheNext() {
		handler.handle(CLASSES).clearClasses();

		assertThat(handler.handle(CLASSES).getClasses(), is(not(empty())));
	}

	@Example
	public void shouldLeaveWhatIsNoDirectoryToTheOtherHandlers() {
		assertThat(handler.handle(CLASSES + "/no-such-directory"), is(nullValue()));
	}

	/* Without a priority Weld asks this handler last, after its own has already read every class */
	@Example
	public void shouldComeBeforeTheHandlersOfWeld() {
		assertThat(OnceIndexedHandler.class.getAnnotation(Priority.class).value(), is(greaterThan(2)));
	}
}
