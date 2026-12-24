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

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.EmptyHttpHeaders;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.ReferenceCountUtil;

/* The container ends an answer without a body twice: with the answer itself, which is whole, and with an empty end after
   it. The sender may have the answer and its next request may be under way before the thread that wrote it gets to the
   second end, which then lands in the middle of the next answer and cuts it short after its head. This stands right in
   front of the container, where an answer with a body is its head and then one source that the body is read from, whose
   end is made further on. A bare end here is therefore always one too many and is dropped, however late it comes. The
   answer to a HEAD request is the one exception, a head that does have a length but only a bare end after it, so that
   one is made whole as well. It is told by the version it carries, which the container takes over from the request as
   it is: requests that are sent without waiting for an answer may be answered in any order. */
final class SingleEnd extends ChannelDuplexHandler {
	/* The version of a HEAD request, which is like any other to everyone else */
	private static final class HeadVersion extends HttpVersion {
		private HeadVersion(final HttpVersion version) {
			super(version.protocolName(), version.majorVersion(), version.minorVersion(),
				version.isKeepAliveDefault());
		}
	}

	@Override
	public void channelRead(final ChannelHandlerContext ctx, final Object message) {
		if (message instanceof HttpRequest request && HttpMethod.HEAD.equals(request.method())) {
			request.setProtocolVersion(new HeadVersion(request.protocolVersion()));
		}

		ctx.fireChannelRead(message);
	}

	@Override
	public void write(final ChannelHandlerContext ctx, final Object message, final ChannelPromise promise) {
		if (message instanceof HttpResponse response) {
			ctx.write(response.protocolVersion() instanceof HeadVersion ? whole(response) : response, promise);
		} else if (message instanceof LastHttpContent) {
			ReferenceCountUtil.release(message);
			promise.setSuccess();
		} else {
			ctx.write(message, promise);
		}
	}

	private static HttpResponse whole(final HttpResponse response) {
		if (response instanceof FullHttpResponse) {
			return response;
		}

		return new DefaultFullHttpResponse(response.protocolVersion(), response.status(), Unpooled.EMPTY_BUFFER,
			response.headers(), EmptyHttpHeaders.INSTANCE);
	}
}
