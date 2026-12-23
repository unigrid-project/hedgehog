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

package org.unigrid.hedgehog.server.rest;

import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response.Status;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import lombok.SneakyThrows;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.GenerationMode;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.lifecycle.BeforeContainer;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import org.unigrid.hedgehog.model.network.Node;
import org.unigrid.hedgehog.model.network.Topology;
import org.unigrid.hedgehog.model.option.PreviewMockUp;

/* The container queues whatever a client sends before a resource reads it, so what a request may hold is bounded
   where it arrives, on a real server, and not by the resource that reads it */
public class RestBodyLimitTest extends BaseRestClientTest {
	private static final long LIMIT = RequestBodyLimit.MAX_REQUEST_BYTES;
	private static final int CHUNK = 64 * 1024;
	private static final int CHUNKS = 64;
	private static final Duration PATIENCE = Duration.ofSeconds(10);
	private static final byte[] CRLF = { '\r', '\n' };
	private static final String SUBMIT = "/ledger/transaction";
	private static final String UPLOAD = "/storage-object/bucket/key";
	private static final String CHUNKED = "Transfer-Encoding: chunked";
	private static final String JSON = "Content-Type: application/json";

	private record Answer(String status, Map<String, String> headers, String body, boolean closed) { }

	@Inject
	private Topology topology;

	/* The submit of the ledger reads its body only on a node run with --preview */
	@BeforeContainer
	private static void turnThePreviewOn() {
		new PreviewMockUp();
	}

	@SneakyThrows
	private SSLSocket connect() {
		final SSLContext context = SSLContext.getInstance("TLS");
		final InetSocketAddress address = (InetSocketAddress) server.getRest().getChannel().localAddress();

		context.init(null, InsecureTrustManagerFactory.INSTANCE.getTrustManagers(), null);

		final SSLSocket socket = (SSLSocket) context.getSocketFactory()
			.createSocket(address.getAddress(), address.getPort());

		socket.setSoTimeout(Math.toIntExact(PATIENCE.toMillis()));
		return socket;
	}

	private static byte[] head(final String request, final List<String> headers) {
		final StringBuilder head = new StringBuilder(request).append(" HTTP/1.1\r\nHost: localhost\r\n");

		headers.forEach(header -> head.append(header).append("\r\n"));
		return head.append("\r\n").toString().getBytes(StandardCharsets.US_ASCII);
	}

	private String bearer() {
		return "Authorization: " + BearerTokenFilter.SCHEME + " " + server.getRest().getToken();
	}

	/* A server that hangs up on a sender that goes on is what is wanted, so a write that fails ends the sending */
	private static void sendChunked(final OutputStream out, final int chunks) {
		final byte[] size = (Integer.toHexString(CHUNK) + "\r\n").getBytes(StandardCharsets.US_ASCII);
		final byte[] data = new byte[CHUNK];

		Arrays.fill(data, (byte) ' ');

		try {
			for (int i = 0; i < chunks; i++) {
				out.write(size);
				out.write(data);
				out.write(CRLF);
			}

			out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
			out.flush();
		} catch (IOException ex) {
			return;
		}
	}

	private static String readLine(final InputStream in) throws IOException {
		final ByteArrayOutputStream line = new ByteArrayOutputStream();

		for (int read = in.read(); read != -1 && read != '\n'; read = in.read()) {
			line.write(read);
		}

		return line.toString(StandardCharsets.US_ASCII).trim();
	}

	/* Headers up to the blank line, then as many body bytes as they announce, then whether the connection ends, which
	   is waited for only where it should: one that stays open for the next request says nothing until the patience ends */
	private static Answer answerOf(final InputStream in, final boolean ends) throws IOException {
		final String status = readLine(in);
		final Map<String, String> headers = new HashMap<>();

		for (String header = readLine(in); !header.isEmpty(); header = readLine(in)) {
			final int colon = header.indexOf(':');

			headers.put(header.substring(0, colon).trim().toLowerCase(), header.substring(colon + 1).trim());
		}

		final int length = Integer.parseInt(headers.getOrDefault("content-length", "0"));
		final String body = new String(in.readNBytes(length), StandardCharsets.UTF_8);

		return new Answer(status, headers, body, ends && isClosed(in));
	}

	private static boolean isClosed(final InputStream in) {
		try {
			return in.read() == -1;
		} catch (SocketTimeoutException ex) {
			return false;
		} catch (IOException ex) {
			return true;
		}
	}

	private Answer answerTo(final String request, final List<String> headers, final Consumer<OutputStream> body) {
		return answerTo(request, headers, body, true);
	}

	@SneakyThrows
	private Answer answerTo(final String request, final List<String> headers, final Consumer<OutputStream> body,
		final boolean ends) {

		try (SSLSocket socket = connect()) {
			final OutputStream out = socket.getOutputStream();

			out.write(head(request, headers));
			out.flush();
			body.accept(out);
			return answerOf(socket.getInputStream(), ends);
		} catch (SocketTimeoutException ex) {
			return new Answer("no answer", Map.of(), "", false);
		}
	}

	private Answer answerTo(final String framing, final Consumer<OutputStream> body) {
		return answerTo("POST " + SUBMIT, List.of(bearer(), JSON, framing), body);
	}

	@Provide
	public Arbitrary<String> paths() {
		return Arbitraries.of(SUBMIT, UPLOAD);
	}

	@Provide
	public Arbitrary<List<String>> withoutTheToken() {
		return Arbitraries.of(List.of(JSON, CHUNKED),
			List.of("Authorization: " + BearerTokenFilter.SCHEME + " " + RestToken.generate(), JSON, CHUNKED));
	}

	private static void assertRefusedForWantOfTheToken(final Answer answer) {
		assertThat(answer.status(), startsWith("HTTP/1.1 " + Status.UNAUTHORIZED.getStatusCode()));
		assertThat(answer.headers().get("www-authenticate"), equalTo(BearerTokenFilter.SCHEME));
		assertThat(answer.body(), equalTo(""));
		assertThat(answer.closed(), is(true));
	}

	/* The answer and the close come while all of the body is still held back, so none of it was waited for */
	@Property(generation = GenerationMode.EXHAUSTIVE)
	public void shouldRefuseARequestWithoutTheTokenBeforeAnyOfItsBody(@ForAll("paths") final String path,
		@ForAll("withoutTheToken") final List<String> headers) {

		assertRefusedForWantOfTheToken(answerTo("POST " + path, headers, out -> { }));
	}

	@Property(generation = GenerationMode.EXHAUSTIVE)
	public void shouldRefuseALargeBodyWithoutTheTokenAndCloseTheConnection(@ForAll("paths") final String path,
		@ForAll("withoutTheToken") final List<String> headers) {

		assertRefusedForWantOfTheToken(answerTo("POST " + path, headers, out -> sendChunked(out, CHUNKS)));
	}

	@Example
	public void shouldRefuseARequestWithoutTheTokenThatHasNoBody() {
		assertRefusedForWantOfTheToken(answerTo("GET /version", List.of(), out -> { }));
	}

	@Example
	public void shouldRefuseAChunkedBodyPastTheLimitAndCloseTheConnection() {
		final Answer answer = answerTo(CHUNKED, out -> sendChunked(out, CHUNKS));

		assertThat(answer.status(), startsWith("HTTP/1.1 " + Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode()));
		assertThat(answer.closed(), is(true));
		assertThat(answer.body(), containsString("A request is at most " + LIMIT + " bytes"));
	}

	@Example
	public void shouldRefuseALengthPastTheLimitBeforeAnyOfTheBodyIsSent() {
		final Answer answer = answerTo("Content-Length: " + (LIMIT + 1), out -> { });

		assertThat(answer.status(), startsWith("HTTP/1.1 " + Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode()));
		assertThat(answer.body(), containsString("A request is at most " + LIMIT + " bytes"));
		assertThat(answer.closed(), is(true));
	}

	@Example
	public void shouldLetABodyAtTheLimitReachTheResource() {
		final Answer answer = answerTo("POST " + SUBMIT, List.of(bearer(), JSON, "Content-Length: " + LIMIT),
			out -> sendLength(out, Math.toIntExact(LIMIT)), false);

		assertThat(answer.status(), startsWith("HTTP/1.1 " + Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode()));
		assertThat(answer.body(), containsString("A request is at most 4096 bytes"));
	}

	@Example
	@SneakyThrows
	public void shouldGoOnAnsweringOthersAfterRefusingOne() {
		answerTo(CHUNKED, out -> sendChunked(out, CHUNKS));

		assertThat(client.get("/version").getStatus(), equalTo(Status.OK.getStatusCode()));
	}

	@SneakyThrows
	private static void sendLength(final OutputStream out, final int length) {
		final byte[] data = new byte[length];

		Arrays.fill(data, (byte) ' ');
		out.write(data);
		out.flush();
	}

	/* A connection that is cut gives the decoder no end of the request, so the resource that reads the body would wait
	   for ever, and is given an end that it reads as the failure it is: a node that is half named is added to nothing */
	@Example
	@SneakyThrows
	public void shouldReleaseTheResourceThatReadsABodyOnceTheSenderIsGone() {
		final BlockedReaders readers = new BlockedReaders();
		final Node node = Node.builder().address(new InetSocketAddress("10.0.0.1", 5)).build();

		try (SSLSocket socket = connect()) {
			final OutputStream out = socket.getOutputStream();

			out.write(head("POST /node", List.of(bearer(), "Content-Type: text/plain", "Content-Length: 14")));
			out.write("10.0.0.1:5".getBytes(StandardCharsets.US_ASCII));
			out.flush();
			await().atMost(PATIENCE).until(() -> !readers.started().isEmpty());
		}

		await().atMost(PATIENCE).untilAsserted(() -> assertThat(readers.started(), empty()));
		await().during(Duration.ofSeconds(1)).atMost(PATIENCE)
			.untilAsserted(() -> assertThat(topology.cloneConfigured(), not(hasItem(node))));
	}
}
