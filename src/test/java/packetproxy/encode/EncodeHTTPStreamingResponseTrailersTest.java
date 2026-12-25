/*
 * Copyright 2019,2023 DeNA Co., Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package packetproxy.encode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jetty.http.HttpField;
import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.http.MetaData;
import org.eclipse.jetty.http2.hpack.HpackDecoder;
import org.eclipse.jetty.http2.hpack.HpackEncoder;
import org.junit.jupiter.api.Test;
import packetproxy.http2.frames.Frame;
import packetproxy.http2.frames.FrameUtils;

/**
 * Tests what an HTTP/2 streaming response sends to the client and what is
 * recorded in the history when the server response ends with trailers.
 */
public class EncodeHTTPStreamingResponseTrailersTest {

	/** HEADERS flag: END_HEADERS. */
	private static final int END_HEADERS = 0x04;

	/** HEADERS flag: END_STREAM. */
	private static final int END_STREAM = 0x01;

	/** HEADERS flag: END_HEADERS | END_STREAM, used by trailers. */
	private static final int END_HEADERS_AND_STREAM = END_HEADERS | END_STREAM;

	private static HttpFields fields(String... nameValues) {

		HttpFields.Mutable fields = HttpFields.build();
		for (int i = 0; i < nameValues.length; i += 2) {

			fields.add(nameValues[i], nameValues[i + 1]);
		}
		return fields;
	}

	private static MetaData.Response response(int status, String... nameValues) {

		return new MetaData.Response(HttpVersion.HTTP_2, status, fields(nameValues));
	}

	private static MetaData trailers(String... nameValues) {

		return new MetaData(HttpVersion.HTTP_2, fields(nameValues));
	}

	/**
	 * Encodes one HPACK block with the given encoder and wraps it in a HEADERS
	 * frame.
	 */
	private static byte[] headersFrame(HpackEncoder encoder, MetaData meta, int flags) throws Exception {

		ByteBuffer buffer = ByteBuffer.allocate(65535);
		encoder.encode(buffer, meta);
		byte[] payload = new byte[buffer.position()];
		buffer.flip();
		buffer.get(payload);
		return new Frame(Frame.Type.HEADERS, flags, 1, payload).toByteArray();
	}

	/**
	 * A DATA frame with an empty payload. A non-empty body would make the proxy
	 * open its database.
	 */
	private static byte[] emptyDataFrame() throws Exception {

		return new Frame(Frame.Type.DATA, 0, 1, new byte[0]).toByteArray();
	}

	private static byte[] concat(byte[]... parts) throws Exception {

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (byte[] part : parts) {

			out.write(part);
		}
		return out.toByteArray();
	}

	/**
	 * The history line the code writes for a status: the reason phrase is taken
	 * from Jetty, as the code does.
	 */
	private static String historyLine(int status) {

		return "history HTTP/2 " + status + " " + HttpStatus.getMessage(status);
	}

	private static String describeHeaders(int flags, MetaData meta) {

		String status = (meta instanceof MetaData.Response) ? " status=" + ((MetaData.Response) meta).getStatus() : "";
		List<String> fieldLines = new ArrayList<>();
		for (HttpField field : meta.getFields()) {

			fieldLines.add(field.getName() + ": " + field.getValue());
		}
		String tail = fieldLines.isEmpty() ? "" : " " + String.join("; ", fieldLines);
		return "client HEADERS flags=" + flags + status + tail;
	}

	/**
	 * Lists the HEADERS and DATA frames the client received, skipping the other
	 * frame types.
	 */
	private static List<String> describeClientFrames(byte[] clientBytes) throws Exception {

		HpackDecoder decoder = new HpackDecoder(4096, 65536);
		List<String> lines = new ArrayList<>();
		for (Frame frame : FrameUtils.parseFrames(clientBytes)) {

			if (frame.getType() == Frame.Type.HEADERS) {

				MetaData meta = decoder.decode(ByteBuffer.wrap(frame.getPayload()));
				lines.add(describeHeaders(frame.getFlags(), meta));
			} else if (frame.getType() == Frame.Type.DATA) {

				lines.add("client DATA flags=" + frame.getFlags() + " length=" + frame.getPayload().length);
			}
		}
		return lines;
	}

	/**
	 * Feeds the server SETTINGS first, as its own chunk, so the HPACK decoder
	 * exists, then feeds each chunk the way the proxy does. Returns the client-side
	 * frames followed by one history line per decoded message.
	 */
	private static List<String> run(byte[]... chunks) throws Exception {

		EncodeHTTPStreamingResponse encoder = new EncodeHTTPStreamingResponse("h2");
		ByteArrayOutputStream clientBytes = new ByteArrayOutputStream();
		List<String> history = new ArrayList<>();
		List<byte[]> allChunks = new ArrayList<>();
		allChunks.add(FrameUtils.SETTINGS);
		allChunks.addAll(List.of(chunks));
		for (byte[] chunk : allChunks) {

			encoder.serverResponseArrived(chunk);
			clientBytes.write(encoder.passThroughServerResponse());
			byte[] available = encoder.serverResponseAvailable();
			while (available != null && available.length > 0) {

				String decoded = new String(encoder.decodeServerResponse(available), StandardCharsets.UTF_8);
				history.add("history " + decoded.split("\r\n", 2)[0]);
				available = encoder.serverResponseAvailable();
			}
		}
		List<String> result = new ArrayList<>(describeClientFrames(clientBytes.toByteArray()));
		result.addAll(history);
		return result;
	}

	@Test
	public void grpcTrailersInSameChunk() throws Exception {

		HpackEncoder encoder = new HpackEncoder(4096, 65536);
		byte[] chunk = concat(headersFrame(encoder, response(200, "content-type", "application/grpc"), END_HEADERS),
				emptyDataFrame(), headersFrame(encoder, trailers("grpc-status", "0"), END_HEADERS_AND_STREAM));

		List<String> expected = List.of("client HEADERS flags=4 status=200 content-type: application/grpc",
				"client DATA flags=0 length=0", "client HEADERS flags=5 grpc-status: 0", historyLine(200));
		assertEquals(expected, run(chunk));
	}

	@Test
	public void grpcTrailersInSeparateChunk() throws Exception {

		HpackEncoder encoder = new HpackEncoder(4096, 65536);
		byte[] firstChunk = concat(
				headersFrame(encoder, response(200, "content-type", "application/grpc"), END_HEADERS),
				emptyDataFrame());
		byte[] secondChunk = headersFrame(encoder, trailers("grpc-status", "0"), END_HEADERS_AND_STREAM);

		List<String> expected = List.of("client HEADERS flags=4 status=200 content-type: application/grpc",
				"client DATA flags=0 length=0", "client HEADERS flags=5 grpc-status: 0", historyLine(200));
		assertEquals(expected, run(firstChunk, secondChunk));
	}

	@Test
	public void trailersWithoutGrpcStatus() throws Exception {

		HpackEncoder encoder = new HpackEncoder(4096, 65536);
		byte[] chunk = concat(headersFrame(encoder, response(200, "content-type", "application/grpc"), END_HEADERS),
				emptyDataFrame(), headersFrame(encoder, trailers("x-checksum", "abc"), END_HEADERS_AND_STREAM));

		List<String> expected = List.of("client HEADERS flags=4 status=200 content-type: application/grpc",
				"client DATA flags=0 length=0", "client HEADERS flags=5 x-checksum: abc", historyLine(200));
		assertEquals(expected, run(chunk));
	}

	@Test
	public void informationalResponseBeforeFinalResponse() throws Exception {

		HpackEncoder encoder = new HpackEncoder(4096, 65536);
		byte[] chunk = concat(headersFrame(encoder, response(103), END_HEADERS),
				headersFrame(encoder, response(200, "content-type", "application/grpc"), END_HEADERS_AND_STREAM));

		List<String> expected = List.of("client HEADERS flags=4 status=103",
				"client HEADERS flags=5 status=200 content-type: application/grpc", historyLine(103), historyLine(200));
		assertEquals(expected, run(chunk));
	}
}
