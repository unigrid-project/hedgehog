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

package org.unigrid.hedgehog.s3.server;

import io.netty.handler.ssl.util.SelfSignedCertificate;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import mockit.Invocation;
import mockit.Mock;
import mockit.MockUp;
import mockit.integration.TestRunnerDecorator;
import net.jqwik.api.Example;
import net.jqwik.api.lifecycle.AfterContainer;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;

/* A self-signed certificate is written into the temporary directory, its key in a file of its own. The server holds both
   in memory once its context is built, and has no use for the files after that. */
public class S3CertificateTest {
	private static final int PATIENCE_MILLIS = 10_000;

	/* The classes after this one run in the same JVM */
	@AfterContainer
	private static void clearTheFake() {
		TestRunnerDecorator.cleanUpAllMocks();
	}

	private static String keyFileOf(final Object certificate) {
		return ((SelfSignedCertificate) certificate).privateKey().getName();
	}

	@Example
	public void deletesTheFilesOfItsCertificateOnceTheContextIsBuilt() throws Exception {
		final List<String> created = new CopyOnWriteArrayList<>();
		final List<String> deleted = new CopyOnWriteArrayList<>();

		new MockUp<SelfSignedCertificate>() {
			@Mock
			void $init(final Invocation invocation) {
				invocation.proceed();
				created.add(keyFileOf(invocation.getInvokedInstance()));
			}

			@Mock
			void delete(final Invocation invocation) {
				deleted.add(keyFileOf(invocation.getInvokedInstance()));
				invocation.proceed();
			}
		};

		final int port = S3Fixture.freePort();
		final S3ServerConfig config = S3ServerConfig.builder().host(S3Fixture.HOST).port(port).tls(true).build();

		try (S3Server server = S3Fixture.start(config, Clock.systemUTC()); Socket socket = new Socket()) {
			socket.connect(new InetSocketAddress(S3Fixture.HOST, port), PATIENCE_MILLIS);

			assertThat(socket.isConnected(), is(true));
			assertThat(created, hasSize(1));
			assertThat(deleted, equalTo(created));
		}
	}
}
