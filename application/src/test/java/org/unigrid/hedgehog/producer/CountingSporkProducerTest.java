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

package org.unigrid.hedgehog.producer;

import java.util.Optional;
import lombok.SneakyThrows;
import net.jqwik.api.Example;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.BeforeContainer;
import net.jqwik.api.lifecycle.PropagationMode;
import org.apache.commons.lang3.reflect.FieldUtils;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import org.unigrid.hedgehog.jqwik.MockitHook;
import org.unigrid.hedgehog.model.option.PreviewMockUp;
import org.unigrid.hedgehog.model.spork.CommunicationSpork;
import org.unigrid.hedgehog.model.spork.SporkDatabase;
import org.unigrid.hedgehog.model.spork.StorageSpork;

/* A spork that no two active keys vouch for, as one whose signer the board switched off, stays in the database but
   decides nothing. A class of its own, as the other tests of the producers let every spork count. */
@AddLifecycleHook(value = MockitHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class CountingSporkProducerTest {
	private static final SporkDatabase DATABASE = SporkDatabase.builder().communicationSpork(new CommunicationSpork())
		.storageSpork(new StorageSpork()).build();

	@BeforeContainer
	private static void turnThePreviewOn() {
		new PreviewMockUp();
	}

	@SneakyThrows
	private static <T> T over(final T producer) {
		FieldUtils.writeField(producer, "sporkDatabase", DATABASE, true);
		return producer;
	}

	@Example
	public void leavesTheProxyOffOnASporkThatDoesNotCount() {
		assertThat(over(new ChainProducer()).proxySettings(), equalTo(Optional.empty()));
	}

	@Example
	public void leavesStorageOffOnASporkThatDoesNotCount() {
		assertThat(over(new StorageProducer()).storageSpork(), equalTo(Optional.empty()));
	}
}
