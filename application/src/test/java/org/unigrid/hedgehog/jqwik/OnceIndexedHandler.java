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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jboss.weld.environment.deployment.discovery.BeanArchiveBuilder;
import org.jboss.weld.environment.deployment.discovery.BeanArchiveHandler;
import org.jboss.weld.environment.deployment.discovery.jandex.Jandex;
import org.jboss.weld.environment.deployment.discovery.jandex.JandexFileSystemBeanArchiveHandler;

/* Indexes a directory of classes once for all the containers of a test run. Weld reads every class of the node again for
   each container it starts, and a network test starts up to twenty. It finds this handler as a service, and the priority
   puts it before the handler of Weld for directories. */
@Priority(100)
public class OnceIndexedHandler implements BeanArchiveHandler {
	private record Archive(Object index, List<String> classes) { }

	private static final Map<String, Optional<Archive>> ARCHIVES = new ConcurrentHashMap<>();

	private static Optional<Archive> archiveOf(String path) {
		return Optional.ofNullable(new JandexFileSystemBeanArchiveHandler().handle(path)).map(found ->
			new Archive(found.getAttribute(Jandex.INDEX_ATTRIBUTE_NAME), List.copyOf(found.getClasses())));
	}

	/* A builder of its own for each container, as Weld takes classes out of it */
	@Override
	public BeanArchiveBuilder handle(String path) {
		return ARCHIVES.computeIfAbsent(path, OnceIndexedHandler::archiveOf).map(archive -> {
			final BeanArchiveBuilder builder = new BeanArchiveBuilder();

			builder.setAttribute(Jandex.INDEX_ATTRIBUTE_NAME, archive.index());
			archive.classes().forEach(builder::addClass);
			return builder;
		}).orElse(null);
	}
}
