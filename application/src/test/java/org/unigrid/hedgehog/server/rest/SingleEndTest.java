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

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.HttpChunkedInput;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.stream.ChunkedStream;
import io.netty.handler.stream.ChunkedWriteHandler;
import io.netty.util.ReferenceCountUtil;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.From;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;
import net.jqwik.api.lifecycle.AfterTry;
import net.jqwik.api.lifecycle.BeforeTry;
import org.apache.commons.lang3.StringUtils;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;

/* The answers are written in the pieces that the container writes them in, and what counts is what the sender of the
   requests gets of them from the codec */
public class SingleEndTest {
	private static final Duration BODY_TIME = Duration.ofSeconds(30);
	private static final Duration LINGER = Duration.ofSeconds(2);
	private static final String TOKEN = RestToken.generate();
	private static final int MOST_ANSWERS = 6;
	private static final String OK = "HTTP/1.1 200 OK\r\n";
	private static final String BODY = "body";

	@RequiredArgsConstructor
	private enum Answer {
		EMPTY(HttpMethod.GET, OK + "content-length: 0\r\n\r\n"),
		WITH_A_LENGTH(HttpMethod.GET, OK + "content-length: 4\r\n\r\n" + BODY),
		CHUNKED(HttpMethod.GET, OK + "transfer-encoding: chunked\r\n\r\n4\r\n" + BODY + "\r\n0\r\n\r\n"),
		HEAD_WITHOUT_A_BODY(HttpMethod.HEAD, OK + "content-length: 0\r\n\r\n"),
		HEAD_OF_A_LENGTH(HttpMethod.HEAD, OK + "content-length: 4\r\n\r\n"),
		HEAD_OF_CHUNKS(HttpMethod.HEAD, OK + "transfer-encoding: chunked\r\n\r\n");

		private final HttpMethod method;
		private final String wire;

		private boolean isEndedTwice() {
			return this == EMPTY || this == HEAD_WITHOUT_A_BODY;
		}

		private HttpResponse head(final HttpVersion version) {
			final HttpResponse head = isEndedTwice() ? new DefaultFullHttpResponse(version, HttpResponseStatus.OK)
				: new DefaultHttpResponse(version, HttpResponseStatus.OK);

			if (this == CHUNKED || this == HEAD_OF_CHUNKS) {
				HttpUtil.setTransferEncodingChunked(head, true);
			} else {
				head.headers().set(HttpHeaderNames.CONTENT_LENGTH, isEndedTwice() ? 0 : BODY.length());
			}

			return head;
		}

		/* The container answers with the version object of the request */
		private List<Object> pieces(final HttpRequest request) {
			final HttpResponse head = head(request.protocolVersion());

			return switch (this) {
				case EMPTY, HEAD_WITHOUT_A_BODY -> List.of(head);
				case HEAD_OF_A_LENGTH, HEAD_OF_CHUNKS -> List.of(head, LastHttpContent.EMPTY_LAST_CONTENT);
				default -> List.of(head, new HttpChunkedInput(new ChunkedStream(
					new ByteArrayInputStream(BODY.getBytes(StandardCharsets.US_ASCII)))));
			};
		}
	}

	private static final class Container extends ChannelInboundHandlerAdapter {
		private final List<HttpRequest> requests = new ArrayList<>();
		private ChannelHandlerContext context;

		@Override
		public void handlerAdded(final ChannelHandlerContext ctx) {
			context = ctx;
		}

		@Override
		public void channelRead(final ChannelHandlerContext ctx, final Object message) {
			if (message instanceof HttpRequest request) {
				requests.add(request);
			}

			ReferenceCountUtil.release(message);
		}

		private void send(final Object piece) {
			context.writeAndFlush(piece);
		}

		private void endAgain() {
			send(LastHttpContent.EMPTY_LAST_CONTENT);
		}
	}

	private Container container;
	private EmbeddedChannel channel;

	@BeforeTry
	@SneakyThrows
	public void openChannel() {
		container = new Container();

		channel = new EmbeddedChannel(false, false, new ChannelInitializer<Channel>() {
			@Override
			protected void initChannel(final Channel connection) {
				connection.pipeline().addLast(new HttpServerCodec(), new ChunkedWriteHandler(), container);
				RestServer.limit(connection.pipeline(), new RequestBodyLimit(new BearerTokenFilter(TOKEN), 0, 0,
					BODY_TIME, LINGER));
			}
		});

		channel.freezeTime();
		channel.register();
	}

	@AfterTry
	public void releaseChannel() {
		channel.finishAndReleaseAll();
	}

	private void ask(final HttpMethod method) {
		channel.writeInbound(Unpooled.copiedBuffer(method + " /ledger HTTP/1.1\r\nHost: localhost\r\nAuthorization: "
			+ BearerTokenFilter.SCHEME + " " + TOKEN + "\r\n\r\n", StandardCharsets.US_ASCII));
	}

	private void passTime(final Duration time) {
		channel.advanceTimeBy(time.toMillis(), TimeUnit.MILLISECONDS);
		channel.runScheduledPendingTasks();
	}

	private String wire() {
		final StringBuilder wire = new StringBuilder();

		for (ByteBuf out = channel.readOutbound(); out != null; out = channel.readOutbound()) {
			wire.append(out.toString(StandardCharsets.US_ASCII));
			out.release();
		}

		return wire.toString();
	}

	/* The second end is written from a thread that may be held up until the next requests are being answered, or have
	   been. Each comes after as many pieces of the answers that follow as its delay says. */
	@Property
	public void shouldSendEveryAnswerWholeHoweverLateTheSecondEndOfAnEmptyOneComes(
		@ForAll @Size(min = 1, max = MOST_ANSWERS) final List<Answer> answers,
		@ForAll @Size(MOST_ANSWERS) final List<@IntRange(min = 0, max = 2 * MOST_ANSWERS) Integer> delays) {

		final List<Integer> late = new ArrayList<>();
		final StringBuilder whole = new StringBuilder();

		for (int i = 0; i < answers.size(); i++) {
			ask(answers.get(i).method);
			whole.append(answers.get(i).wire);

			for (final Object piece : answers.get(i).pieces(container.requests.get(i))) {
				container.send(piece);
				late.replaceAll(delay -> delay - 1);

				if (answers.get(i).isEndedTwice()) {
					late.add(delays.get(i));
				}

				late.stream().filter(delay -> delay <= 0).forEach(due -> container.endAgain());
				late.removeIf(delay -> delay <= 0);
			}

			assertThat(wire(), equalTo(whole.toString()));
			whole.setLength(0);
		}

		late.forEach(due -> container.endAgain());
		assertThat(wire(), equalTo(""));
		passTime(BODY_TIME.minusMillis(1));
		assertThat(channel.isActive(), is(true));
		passTime(Duration.ofMillis(1));
		assertThat(channel.isActive(), is(false));
	}

	/* A request that is being answered is not over, however long its resource takes for the body */
	@Example
	public void shouldNotTakeTheSecondEndForTheEndOfTheAnswerThatIsUnderWay() {
		ask(HttpMethod.GET);
		Answer.EMPTY.pieces(container.requests.get(0)).forEach(container::send);
		ask(HttpMethod.GET);

		final List<Object> pieces = Answer.WITH_A_LENGTH.pieces(container.requests.get(1));

		container.send(pieces.get(0));
		container.endAgain();
		passTime(BODY_TIME.multipliedBy(2));
		assertThat(channel.isActive(), is(true));
		wire();

		container.send(pieces.get(1));
		assertThat(wire(), equalTo(BODY));
	}

	/* The second end ends no request that came early and is still to be answered */
	@Example
	public void shouldTakeAnAnswerThatIsEndedTwiceForOneAnswer() {
		ask(HttpMethod.GET);
		ask(HttpMethod.GET);
		Answer.EMPTY.pieces(container.requests.get(0)).forEach(container::send);
		container.endAgain();
		passTime(BODY_TIME.multipliedBy(2));

		assertThat(wire(), equalTo(Answer.EMPTY.wire));
		assertThat(channel.isActive(), is(true));
	}

	/* The container answers requests that were sent without waiting side by side, so a quick one overtakes a slow one.
	   Each of them is answered nonetheless, and the connection is over once nothing is asked any more. */
	@Property
	public void shouldEndEachAnswerWhateverOrderTheyComeIn(
		@ForAll @Size(min = 2, max = MOST_ANSWERS) final List<@From("answersWithoutABody") Answer> answers,
		@ForAll final Random random) {

		final List<Integer> order = new ArrayList<>(IntStream.range(0, answers.size()).boxed().toList());

		Collections.shuffle(order, random);
		answers.forEach(answer -> ask(answer.method));

		for (final int next : order) {
			answers.get(next).pieces(container.requests.get(next)).forEach(container::send);

			if (answers.get(next).isEndedTwice()) {
				container.endAgain();
			}
		}

		assertThat(StringUtils.countMatches(wire(), OK), equalTo(answers.size()));
		assertThat(channel.isActive(), is(true));
		passTime(BODY_TIME);
		assertThat(channel.isActive(), is(false));
	}

	/* The codec takes the answers for those of the requests in their order, so one with a body may lose it here */
	@Provide
	public Arbitrary<Answer> answersWithoutABody() {
		return Arbitraries.of(Answer.EMPTY, Answer.HEAD_WITHOUT_A_BODY, Answer.HEAD_OF_A_LENGTH);
	}
}
