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

package org.unigrid.hedgehog.command.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import mockit.Invocation;
import mockit.Mock;
import mockit.MockUp;
import org.slf4j.LoggerFactory;
import org.unigrid.hedgehog.client.rest.ResponseOddityException;
import org.unigrid.hedgehog.client.rest.RestClient;
import org.unigrid.hedgehog.model.JsonConfiguration;
import org.unigrid.hedgehog.model.option.RestOptions;
import org.unigrid.hedgehog.model.spork.BoardKeysRecordFixture;
import org.unigrid.hedgehog.server.rest.RestToken;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class RestCommandFixture {
	/* A node on this machine, since the ledger commands ask for the chain of any other */
	public static final String HOST = "localhost";
	public static final int PORT = 4321;
	public static final String TOKEN = "fixture-token";

	static {
		/* Logback reports its own start-up on stdout, which must not end up in the output of a command */
		LoggerFactory.getILoggerFactory();

		/* JMockit calls the fakes reflectively, but a test run only opens the packages of the tests it selects */
		RestCommandFixture.class.getModule().addOpens(RestCommandFixture.class.getPackageName(),
			MockUp.class.getModule());
	}

	public record Connection(String host, int port, boolean secure, String token) { }

	public record Request(String method, String location, Optional<Entity<?>> entity,
		Optional<MultivaluedMap<String, Object>> headers) { }

	/* The request is the last one sent, the requests are all of them in the order they were sent */
	public record Result(Optional<Connection> connection, boolean closed, Optional<Request> request, String out,
		String err, List<Request> requests) { }

	/* What the node answers each request with, for a command that sends more than one */
	public interface Answer {
		Response respond(Request request) throws ResponseOddityException;
	}

	private interface Token {
		String resolve() throws IOException;
	}

	/* A node that commands talk to until another one takes its place, and what they did with it */
	public static final class Exchange {
		private static final String PRIVATE_KEY = "privateKey";

		private final String host;
		private final Token token;
		private final Answer answer;
		private final boolean takesUnboundedPosts;
		private final List<Request> requests = new ArrayList<>();
		private Optional<Connection> connection = Optional.empty();
		private Optional<Request> request = Optional.empty();
		private boolean closed;

		private Exchange(String host, Token token, Answer answer, boolean takesUnboundedPosts) {
			this.host = host;
			this.token = token;
			this.answer = answer;
			this.takesUnboundedPosts = takesUnboundedPosts;
		}

		public List<Request> requests() {
			return requests;
		}

		public boolean connected() {
			return connection.isPresent();
		}

		public boolean closed() {
			return closed;
		}

		/* A board key is used on this machine alone, so no command may send one in any header */
		private Response respond(String method, String location, Entity<?> entity,
			MultivaluedMap<String, Object> headers) throws ResponseOddityException {

			final Request sent = new Request(method, location, Optional.ofNullable(entity),
				Optional.ofNullable(headers));

			if (Objects.nonNull(headers) && headers.keySet().stream().anyMatch(PRIVATE_KEY::equalsIgnoreCase)) {
				throw new AssertionError("A private key went out in a header to " + location);
			}

			request = Optional.of(sent);
			requests.add(sent);
			return answer.respond(sent);
		}
	}

	private static volatile Exchange current;

	/* A node of the ledger, which a command may never wait for without an end once it has posted a transaction */
	public static Exchange openLedger(String host, Answer answer) {
		return open(new Exchange(host, () -> TOKEN, answer, false));
	}

	/* Making a fake rewrites the class that it stands for, and the JVM then throws away what it had compiled, which took
	   most of the time of a command. So the fakes are made once and ask the node of the moment, and are made again only
	   where a test cleared them or put its own in front, which the port tells. */
	private static Exchange open(Exchange exchange) {
		current = exchange;

		if (RestOptions.getPort() != PORT) {
			fakeOptions();
			new FakeClient();
			readsBackItsEntity();
		}

		return exchange;
	}

	public static Result run(Runnable command, Response canned) {
		return run(HOST, command, () -> TOKEN, request -> canned);
	}

	public static Result run(Runnable command, Answer answer) {
		return run(HOST, command, () -> TOKEN, answer);
	}

	/* With the record of the board keys of this machine kept in the directory given, from one command to the next */
	public static Result run(Runnable command, Answer answer, Path recordDirectory) {
		return run(HOST, command, () -> TOKEN, answer, recordDirectory);
	}

	public static Result runWithOddity(Runnable command, ResponseOddityException oddity) {
		return run(HOST, command, () -> TOKEN, request -> {
			throw oddity;
		});
	}

	/* A node that does not answer: the client reports the socket error that it ran into as an exception of its own */
	public static Answer unreachable(IOException cause) {
		return request -> {
			throw new ProcessingException(cause);
		};
	}

	public static Result runWithoutToken(Runnable command, IOException unreadable) {
		return run(HOST, command, () -> {
			throw unreadable;
		}, request -> {
			throw new IllegalStateException("A request went out without a token");
		});
	}

	/* A record of the board keys of its own for each command, in memory: the data directory of the user who runs the
	   tests may hold one of a network */
	private static Result run(String host, Runnable command, Token token, Answer answer) {
		return run(host, command, token, answer, Jimfs.newFileSystem(Configuration.unix()).getPath("/data"));
	}

	private static Result run(String host, Runnable command, Token token, Answer answer, Path recordDirectory) {
		final Exchange exchange = open(new Exchange(host, token, answer, true));
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		final ByteArrayOutputStream err = new ByteArrayOutputStream();
		final PrintStream originalOut = System.out;
		final PrintStream originalErr = System.err;

		BoardKeysRecordFixture.keepIn(recordDirectory);
		System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
		System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));

		try {
			command.run();
		} finally {
			System.setOut(originalOut);
			System.setErr(originalErr);
		}

		return new Result(exchange.connection, exchange.closed, exchange.request, out.toString(StandardCharsets.UTF_8),
			err.toString(StandardCharsets.UTF_8), List.copyOf(exchange.requests));
	}

	private static void fakeOptions() {
		new MockUp<RestOptions>() {
			@Mock public String getHost() {
				return current.host;
			}

			@Mock public int getPort() {
				return PORT;
			}
		};

		new MockUp<RestToken>() {
			@Mock public String resolve() throws IOException {
				return current.token.resolve();
			}
		};
	}

	/* An outbound response refuses to be read, but a command reads what the daemon sent: the canned entity */
	private static void readsBackItsEntity() {
		new MockUp<Response>(Response.ok().build().getClass()) {
			@Mock public Object readEntity(Invocation invocation, Class<?> type) {
				final Object entity = invocation.<Response>getInvokedInstance().getEntity();

				return type == InputStream.class ? streamOf(entity) : entity;
			}

			/* A body that the node sent as text is read into the type asked for, as the client reads it */
			@Mock public Object readEntity(Invocation invocation, GenericType<?> type) {
				final Object entity = invocation.<Response>getInvokedInstance().getEntity();

				return entity instanceof String body && type.getRawType() != String.class ? read(body, type) : entity;
			}
		};
	}

	private static Object read(String body, GenericType<?> type) {
		final ObjectMapper mapper = new JsonConfiguration().getContext(Object.class);

		try {
			return mapper.readValue(body, mapper.constructType(type.getType()));
		} catch (JsonProcessingException ex) {
			throw new ProcessingException(ex);
		}
	}

	private static InputStream streamOf(Object entity) {
		if (entity instanceof InputStream stream) {
			return stream;
		}

		return new ByteArrayInputStream(entity instanceof byte[] bytes ? bytes
			: entity.toString().getBytes(StandardCharsets.UTF_8));
	}

	private static final class FakeClient extends MockUp<RestClient> {
		/* Every shorter constructor delegates here, and a faked constructor still makes its delegating call */
		@Mock public void $init(String host, int port, boolean secure, String token, Duration readTimeout) {
			current.connection = Optional.of(new Connection(host, port, secure, token));
		}

		@Mock public Response get(String location) throws ResponseOddityException {
			return current.respond(HttpMethod.GET, location, null, null);
		}

		@Mock public Response getWithHeaders(String location, MultivaluedMap<String, Object> headers)
			throws ResponseOddityException {

			return current.respond(HttpMethod.GET, location, null, headers);
		}

		@Mock public Response post(String location, Entity<?> entity) throws ResponseOddityException {
			if (!current.takesUnboundedPosts) {
				throw new AssertionError("A request that may wait for ever went out to " + location);
			}

			return current.respond(HttpMethod.POST, location, entity, null);
		}

		@Mock public Response postBounded(String location, Entity<?> entity) throws ResponseOddityException {
			return current.respond(HttpMethod.POST, location, entity, null);
		}

		/* The command closes a streamed body once sent, so its bytes are kept instead, and its length is the
		   Content-Length that the connection announces */
		@Mock public Response postStream(String location, InputStream body, long length)
			throws ResponseOddityException, IOException {

			return current.respond(HttpMethod.POST, location, Entity.entity(body.readAllBytes(),
				MediaType.APPLICATION_OCTET_STREAM), new MultivaluedHashMap<>(Map.of(HttpHeaders.CONTENT_LENGTH, length)));
		}

		@Mock public Response put(String location, Entity<?> entity) throws ResponseOddityException {
			return current.respond(HttpMethod.PUT, location, entity, null);
		}

		@Mock public Response delete(String location) throws ResponseOddityException {
			return current.respond(HttpMethod.DELETE, location, null, null);
		}

		@Mock public Response deleteWithHeaders(String location, MultivaluedMap<String, Object> headers)
			throws ResponseOddityException {

			return current.respond(HttpMethod.DELETE, location, null, headers);
		}

		@Mock public void close() {
			current.closed = true;
		}
	}
}
