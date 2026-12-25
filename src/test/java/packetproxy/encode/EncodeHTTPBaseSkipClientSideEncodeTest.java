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
import org.junit.jupiter.api.Test;
import packetproxy.http.Http;
import packetproxy.http2.Http2;
import packetproxy.http2.frames.FrameUtils;
import packetproxy.http3.service.Http3;
import packetproxy.http3.value.frame.SettingsFrame;
import packetproxy.quic.value.QuicMessage;
import packetproxy.quic.value.QuicMessages;
import packetproxy.quic.value.StreamId;

/**
 * Tests that a request carrying X-PacketProxy-Skip-ClientSideEncode does not
 * disable response encoding for other requests on the same connection.
 */
public class EncodeHTTPBaseSkipClientSideEncodeTest {

	private static final String SKIP_HEADER = "X-PacketProxy-Skip-ClientSideEncode";

	private static final String DECODED_PREFIX = "decoded(";

	private static final String DECODED_SUFFIX = ")";

	private static final byte HPACK_LITERAL_WITHOUT_INDEXING_NEW_NAME = 0x00;

	private static final byte HTTP2_FRAME_TYPE_HEADERS = 0x01;

	private static final int HTTP2_FLAG_END_STREAM = 0x01;

	private static final int HTTP2_FLAG_END_HEADERS = 0x04;

	private static class TestEncoder extends EncodeHTTPBase {

		TestEncoder(String ALPN) throws Exception {
			super(ALPN);
		}

		@Override
		public String getName() {
			return "Test";
		}

		@Override
		protected Http decodeClientRequestHttp(Http inputHttp) {
			return inputHttp;
		}

		@Override
		protected Http encodeClientRequestHttp(Http inputHttp) {
			return inputHttp;
		}

		@Override
		protected Http decodeServerResponseHttp(Http inputHttp) {

			String body = new String(inputHttp.getBody(), StandardCharsets.UTF_8);
			inputHttp.setBody((DECODED_PREFIX + body + DECODED_SUFFIX).getBytes(StandardCharsets.UTF_8));
			return inputHttp;
		}

		@Override
		protected Http encodeServerResponseHttp(Http inputHttp) {

			String body = new String(inputHttp.getBody(), StandardCharsets.UTF_8);
			String original = body.substring(DECODED_PREFIX.length(), body.length() - DECODED_SUFFIX.length());
			inputHttp.setBody(original.getBytes(StandardCharsets.UTF_8));
			return inputHttp;
		}
	}

	/**
	 * Server-side peer that turns response text into wire frames, and the
	 * client-side receiver that reads what the proxy sends back. Each keeps its
	 * HPACK state for the whole connection, so one instance is used per direction
	 * per test.
	 */
	private static class Http2Peers {

		final Http2 serverPeer = new Http2();

		final Http2 clientReceiver = new Http2();

		Http2Peers() throws Exception {
		}
	}

	/**
	 * The proxy decodes HPACK only after it has seen the peer's SETTINGS frame, so
	 * each side of the connection receives one before any HEADERS frame.
	 */
	private static void startConnection(TestEncoder encoder, Http2Peers peers) throws Exception {

		encoder.clientRequestArrived(FrameUtils.SETTINGS);
		encoder.serverResponseArrived(FrameUtils.SETTINGS);
		peers.clientReceiver.serverResponseArrived(FrameUtils.SETTINGS);
	}

	private static void writeHpackString(ByteArrayOutputStream block, String value) {

		byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
		block.write(bytes.length);
		block.writeBytes(bytes);
	}

	/**
	 * Builds one HEADERS frame with END_STREAM and END_HEADERS. The header block
	 * uses literal fields without indexing, so the proxy's HPACK decoder reads them
	 * without depending on any earlier frame.
	 */
	private static byte[] requestHeadersFrame(int streamId, List<String[]> headers) {

		ByteArrayOutputStream block = new ByteArrayOutputStream();
		for (String[] header : headers) {
			block.write(HPACK_LITERAL_WITHOUT_INDEXING_NEW_NAME);
			writeHpackString(block, header[0]);
			writeHpackString(block, header[1]);
		}
		byte[] payload = block.toByteArray();

		ByteBuffer frame = ByteBuffer.allocate(9 + payload.length);
		frame.put((byte) (payload.length >>> 16));
		frame.put((byte) (payload.length >>> 8));
		frame.put((byte) payload.length);
		frame.put(HTTP2_FRAME_TYPE_HEADERS);
		frame.put((byte) (HTTP2_FLAG_END_STREAM | HTTP2_FLAG_END_HEADERS));
		frame.putInt(streamId);
		frame.put(payload);
		return frame.array();
	}

	private static void request(TestEncoder encoder, int streamId, boolean skip) throws Exception {

		List<String[]> headers = new ArrayList<>();
		headers.add(new String[]{":method", "GET"});
		headers.add(new String[]{":scheme", "https"});
		headers.add(new String[]{":authority", "example.test"});
		headers.add(new String[]{":path", "/stream" + streamId});
		if (skip) {
			headers.add(new String[]{SKIP_HEADER.toLowerCase(), "true"});
		}

		encoder.clientRequestArrived(requestHeadersFrame(streamId, headers));
		byte[] data = encoder.clientRequestAvailable();
		encoder.encodeClientRequest(encoder.decodeClientRequest(data));
	}

	private static String response(TestEncoder encoder, Http2Peers peers, int streamId, String body) throws Exception {

		String responseText = "HTTP/1.1 200 OK\r\n" + "X-PacketProxy-HTTP2-Stream-Id: " + streamId + "\r\n"
				+ "X-PacketProxy-HTTP2-Flags: " + HTTP2_FLAG_END_HEADERS + "\r\n" + "X-PacketProxy-HTTP2-Type: 1\r\n"
				+ "\r\n" + body;
		encoder.serverResponseArrived(
				peers.serverPeer.encodeServerResponse(responseText.getBytes(StandardCharsets.UTF_8)));
		byte[] data = encoder.serverResponseAvailable();
		byte[] out = encoder.encodeServerResponse(encoder.decodeServerResponse(data));

		peers.clientReceiver.serverResponseArrived(out);
		byte[] received = peers.clientReceiver.serverResponseAvailable();
		Http http = Http.create(peers.clientReceiver.decodeServerResponse(received));
		return new String(http.getBody(), StandardCharsets.UTF_8);
	}

	private static String http1Exchange(TestEncoder encoder, String path, boolean skip, String body) throws Exception {

		String requestText = "GET " + path + " HTTP/1.1\r\nHost: example.test\r\n"
				+ (skip ? SKIP_HEADER + ": true\r\n" : "") + "\r\n";
		encoder.clientRequestArrived(requestText.getBytes(StandardCharsets.UTF_8));
		byte[] requestData = encoder.clientRequestAvailable();
		encoder.encodeClientRequest(encoder.decodeClientRequest(requestData));

		String responseText = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: " + body.length()
				+ "\r\n\r\n" + body;
		encoder.serverResponseArrived(responseText.getBytes(StandardCharsets.UTF_8));
		byte[] responseData = encoder.serverResponseAvailable();
		byte[] out = encoder.encodeServerResponse(encoder.decodeServerResponse(responseData));
		return new String(Http.create(out).getBody(), StandardCharsets.UTF_8);
	}

	@Test
	public void http2OtherStreamIsEncodedAfterSkippedRequest() throws Exception {

		TestEncoder encoder = new TestEncoder("h2");
		Http2Peers peers = new Http2Peers();
		startConnection(encoder, peers);

		List<String> received = new ArrayList<>();
		request(encoder, 1, true);
		received.add(response(encoder, peers, 1, "one"));
		request(encoder, 3, false);
		received.add(response(encoder, peers, 3, "three"));

		assertEquals(List.of("decoded(one)", "three"), received);
	}

	@Test
	public void http2ResponsesInReverseOrder() throws Exception {

		TestEncoder encoder = new TestEncoder("h2");
		Http2Peers peers = new Http2Peers();
		startConnection(encoder, peers);

		List<String> received = new ArrayList<>();
		request(encoder, 1, true);
		request(encoder, 3, false);
		received.add(response(encoder, peers, 3, "three"));
		received.add(response(encoder, peers, 1, "one"));

		assertEquals(List.of("three", "decoded(one)"), received);
	}

	@Test
	public void http1NextRequestIsEncodedAfterSkippedRequest() throws Exception {

		TestEncoder encoder = new TestEncoder("http/1.1");

		List<String> received = new ArrayList<>();
		received.add(http1Exchange(encoder, "/one", true, "one"));
		received.add(http1Exchange(encoder, "/two", false, "two"));

		assertEquals(List.of("decoded(one)", "two"), received);
	}

	private static final long HTTP3_FRAME_TYPE_DATA = 0x00;

	private static final long HTTP3_FRAME_TYPE_HEADERS = 0x01;

	private static final byte HTTP3_STREAM_TYPE_CONTROL = 0x00;

	private static final int HTTP3_CLIENT_CONTROL_STREAM_ID = 0x2;

	/**
	 * Writes a QPACK integer with the given prefix size; firstByte holds the bits
	 * above the prefix.
	 */
	private static void writeQpackInteger(ByteArrayOutputStream out, int prefixBits, int firstByte, int value) {

		int max = (1 << prefixBits) - 1;
		if (value < max) {
			out.write(firstByte | value);
			return;
		}
		out.write(firstByte | max);
		int rest = value - max;
		while (rest >= 0x80) {
			out.write((rest & 0x7f) | 0x80);
			rest >>>= 7;
		}
		out.write(rest);
	}

	/** Literal field line with a literal name and value, neither Huffman coded. */
	private static void writeQpackLiteral(ByteArrayOutputStream block, String name, String value) {

		byte[] nameBytes = name.getBytes(StandardCharsets.US_ASCII);
		byte[] valueBytes = value.getBytes(StandardCharsets.US_ASCII);
		writeQpackInteger(block, 3, 0x20, nameBytes.length);
		block.writeBytes(nameBytes);
		writeQpackInteger(block, 7, 0x00, valueBytes.length);
		block.writeBytes(valueBytes);
	}

	/**
	 * Writes a QUIC variable-length integer. Only values below 16384 are needed
	 * here.
	 */
	private static void writeQuicVarint(ByteArrayOutputStream out, long value) {

		if (value < 64) {
			out.write((int) value);
		} else if (value < 16384) {
			out.write((int) (0x40 | (value >>> 8)));
			out.write((int) (value & 0xff));
		} else {
			throw new IllegalArgumentException("value too large for this test helper");
		}
	}

	private static void writeHttp3Frame(ByteArrayOutputStream stream, long type, byte[] payload) {

		writeQuicVarint(stream, type);
		writeQuicVarint(stream, payload.length);
		stream.writeBytes(payload);
	}

	/**
	 * Wraps the stream data of one bidirectional stream in the message format the
	 * proxy reads.
	 */
	private static byte[] http3Messages(int streamId, byte[] streamData) {

		return QuicMessages.of(QuicMessage.of(StreamId.of(streamId), streamData)).getBytes();
	}

	private static void http3Request(TestEncoder encoder, int streamId, boolean skip) throws Exception {

		ByteArrayOutputStream block = new ByteArrayOutputStream();
		block.write(0x00);
		block.write(0x00);
		writeQpackLiteral(block, ":method", "GET");
		writeQpackLiteral(block, ":scheme", "https");
		writeQpackLiteral(block, ":authority", "example.test");
		writeQpackLiteral(block, ":path", "/stream" + streamId);
		if (skip) {
			writeQpackLiteral(block, SKIP_HEADER.toLowerCase(), "true");
		}
		ByteArrayOutputStream stream = new ByteArrayOutputStream();
		writeHttp3Frame(stream, HTTP3_FRAME_TYPE_HEADERS, block.toByteArray());

		encoder.clientRequestArrived(http3Messages(streamId, stream.toByteArray()));
		byte[] data = encoder.clientRequestAvailable();
		encoder.encodeClientRequest(encoder.decodeClientRequest(data));
	}

	private static String http3Response(TestEncoder encoder, Http3 clientReceiver, int streamId, String body)
			throws Exception {

		ByteArrayOutputStream block = new ByteArrayOutputStream();
		block.write(0x00);
		block.write(0x00);
		writeQpackLiteral(block, ":status", "200");
		ByteArrayOutputStream stream = new ByteArrayOutputStream();
		writeHttp3Frame(stream, HTTP3_FRAME_TYPE_HEADERS, block.toByteArray());
		writeHttp3Frame(stream, HTTP3_FRAME_TYPE_DATA, body.getBytes(StandardCharsets.UTF_8));

		encoder.serverResponseArrived(http3Messages(streamId, stream.toByteArray()));
		byte[] data = encoder.serverResponseAvailable();
		byte[] out = encoder.encodeServerResponse(encoder.decodeServerResponse(data));

		clientReceiver.serverResponseArrived(out);
		byte[] received = clientReceiver.serverResponseAvailable();
		Http http = Http.create(clientReceiver.decodeServerResponse(received));
		return new String(http.getBody(), StandardCharsets.UTF_8);
	}

	/**
	 * Sends the client's control stream with SETTINGS and lets the proxy read it,
	 * as the pass-through step does on a live connection.
	 */
	private static void http3ClientSettings(TestEncoder encoder) throws Exception {

		ByteArrayOutputStream stream = new ByteArrayOutputStream();
		stream.write(HTTP3_STREAM_TYPE_CONTROL);
		stream.writeBytes(SettingsFrame.generateSettingsFrameWithDefaultValue().getBytes());
		encoder.clientRequestArrived(http3Messages(HTTP3_CLIENT_CONTROL_STREAM_ID, stream.toByteArray()));
		encoder.passThroughClientRequest();
	}

	@Test
	public void http3OtherStreamIsEncodedAfterSkippedRequest() throws Exception {

		TestEncoder encoder = new TestEncoder("h3");
		Http3 clientReceiver = new Http3();
		http3ClientSettings(encoder);

		List<String> received = new ArrayList<>();
		http3Request(encoder, 0, true);
		received.add(http3Response(encoder, clientReceiver, 0, "one"));
		http3Request(encoder, 4, false);
		received.add(http3Response(encoder, clientReceiver, 4, "three"));

		assertEquals(List.of("decoded(one)", "three"), received);
	}
}
