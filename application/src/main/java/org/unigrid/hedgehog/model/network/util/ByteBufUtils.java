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

package org.unigrid.hedgehog.model.network.util;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.util.CharsetUtil;

public class ByteBufUtils {
	/* The text comes from a peer, so it is refused unless it ends within the bound, before anything is allocated */
	public static String readNullTerminatedString(ByteBuf src, int maxLength) {
		final int length = src.bytesBefore(Math.min(src.readableBytes(), maxLength + 1), (byte) 0);

		if (length < 0) {
			throw new CorruptedFrameException("A text does not end within " + maxLength + " bytes");
		}

		final byte[] result = new byte[length];

		src.readBytes(result);
		src.skipBytes(1 /* The zero that ends the text */);
		return new String(result, CharsetUtil.UTF_8);
	}

	public static void writeNullTerminatedString(String src, ByteBuf dest) {
		dest.writeBytes(src.getBytes(CharsetUtil.UTF_8));
		dest.writeZero(1); /* Null terminate */
	}

	public static void writeBytes(ByteBuf dest, byte[] bytes) {
		dest.writeInt(bytes.length);
		dest.writeBytes(bytes);
	}

	public static byte[] readBytes(ByteBuf src, int max) {
		final int length = src.readInt();

		if (length < 0 || length > max) {
			throw new IllegalArgumentException("Invalid byte array length " + length + ", at most " + max);
		}

		return readFixed(src, length);
	}

	/* Slicing first makes a forged length fail on the bytes actually present, before anything is allocated */
	public static byte[] readFixed(ByteBuf src, int size) {
		return ByteBufUtil.getBytes(src.readSlice(size));
	}

	public static void writeCount(ByteBuf dest, int count, int max) {
		requireAtMost(count, max);
		dest.writeShort(count);
	}

	public static int readCount(ByteBuf src, int max) {
		final int count = src.readUnsignedShort();

		requireAtMost(count, max);
		return count;
	}

	private static void requireAtMost(int count, int max) {
		if (count > max) {
			throw new IllegalArgumentException("At most " + max + " items fit in one packet, found " + count);
		}
	}
}
