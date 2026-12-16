/*
 * Copyright 2013 The Netty Project
 *
 * The Netty Project licenses this file to you under the Apache License,
 * version 2.0 (the "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at:
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations
 * under the License.
 */
package io.netty.handler.codec.http;


import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.CharsetUtil;
import io.netty.util.ReferenceCountUtil;
import org.junit.Test;

import java.util.List;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.junit.Assert.*;

public class HttpRequestDecoderTest {
    private static final byte[] CONTENT_CRLF_DELIMITERS = createContent("\r\n");
    private static final byte[] CONTENT_LF_DELIMITERS = createContent("\n");
    private static final byte[] CONTENT_MIXED_DELIMITERS = createContent("\r\n", "\n");
    private static final int CONTENT_LENGTH = 8;

    private static byte[] createContent(String... lineDelimiters) {
        String lineDelimiter;
        String lineDelimiter2;
        if (lineDelimiters.length == 2) {
            lineDelimiter = lineDelimiters[0];
            lineDelimiter2 = lineDelimiters[1];
        } else {
            lineDelimiter = lineDelimiters[0];
            lineDelimiter2 = lineDelimiters[0];
        }
        return ("GET /some/path?foo=bar&wibble=eek HTTP/1.1" + "\r\n" +
                "Upgrade: WebSocket" + lineDelimiter2 +
                "Connection: Upgrade" + lineDelimiter +
                "Host: localhost" + lineDelimiter2 +
                "Origin: http://localhost:8080" + lineDelimiter +
                "Sec-WebSocket-Key1: 10  28 8V7 8 48     0" + lineDelimiter2 +
                "Sec-WebSocket-Key2: 8 Xt754O3Q3QW 0   _60" + lineDelimiter +
                "Content-Length: " + CONTENT_LENGTH + lineDelimiter2 +
                "\r\n"  +
                "12345678").getBytes(CharsetUtil.US_ASCII);
    }

    @Test
    public void testDecodeWholeRequestAtOnceCRLFDelimiters() {
        testDecodeWholeRequestAtOnce(CONTENT_CRLF_DELIMITERS);
    }

    @Test
    public void testDecodeWholeRequestAtOnceLFDelimiters() {
        testDecodeWholeRequestAtOnce(CONTENT_LF_DELIMITERS);
    }

    @Test
    public void testDecodeWholeRequestAtOnceMixedDelimiters() {
        testDecodeWholeRequestAtOnce(CONTENT_MIXED_DELIMITERS);
    }

    private static void testDecodeWholeRequestAtOnce(byte[] content) {
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(content)));
        HttpRequest req = (HttpRequest) channel.readInbound();
        assertNotNull(req);
        checkHeaders(req.headers());
        LastHttpContent c = (LastHttpContent) channel.readInbound();
        assertEquals(CONTENT_LENGTH, c.content().readableBytes());
        assertEquals(
                Unpooled.wrappedBuffer(content, content.length - CONTENT_LENGTH, CONTENT_LENGTH),
                c.content().readBytes(CONTENT_LENGTH));
        c.release();

        assertFalse(channel.finish());
        assertNull(channel.readInbound());
    }

    private static void checkHeaders(HttpHeaders headers) {
        assertEquals(7, headers.names().size());
        checkHeader(headers, "Upgrade", "WebSocket");
        checkHeader(headers, "Connection", "Upgrade");
        checkHeader(headers, "Host", "localhost");
        checkHeader(headers, "Origin", "http://localhost:8080");
        checkHeader(headers, "Sec-WebSocket-Key1", "10  28 8V7 8 48     0");
        checkHeader(headers, "Sec-WebSocket-Key2", "8 Xt754O3Q3QW 0   _60");
        checkHeader(headers, "Content-Length", String.valueOf(CONTENT_LENGTH));
    }

    private static void checkHeader(HttpHeaders headers, String name, String value) {
        List<String> header1 = headers.getAll(name);
        assertEquals(1, header1.size());
        assertEquals(value, header1.get(0));
    }

    @Test
    public void testDecodeWholeRequestInMultipleStepsCRLFDelimiters() {
        testDecodeWholeRequestInMultipleSteps(CONTENT_CRLF_DELIMITERS);
    }

    @Test
    public void testDecodeWholeRequestInMultipleStepsLFDelimiters() {
        testDecodeWholeRequestInMultipleSteps(CONTENT_LF_DELIMITERS);
    }

    @Test
    public void testDecodeWholeRequestInMultipleStepsMixedDelimiters() {
        testDecodeWholeRequestInMultipleSteps(CONTENT_MIXED_DELIMITERS);
    }

    private static void testDecodeWholeRequestInMultipleSteps(byte[] content) {
        for (int i = 1; i < content.length; i++) {
            testDecodeWholeRequestInMultipleSteps(content, i);
        }
    }

    private static void testDecodeWholeRequestInMultipleSteps(byte[] content, int fragmentSize) {
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        int headerLength = content.length - CONTENT_LENGTH;

        // split up the header
        for (int a = 0; a < headerLength;) {
            int amount = fragmentSize;
            if (a + amount > headerLength) {
                amount = headerLength -  a;
            }

            // if header is done it should produce a HttpRequest
            channel.writeInbound(Unpooled.wrappedBuffer(content, a, amount));
            a += amount;
        }

        for (int i = CONTENT_LENGTH; i > 0; i --) {
            // Should produce HttpContent
            channel.writeInbound(Unpooled.wrappedBuffer(content, content.length - i, 1));
        }

        HttpRequest req = (HttpRequest) channel.readInbound();
        assertNotNull(req);
        checkHeaders(req.headers());

        for (int i = CONTENT_LENGTH; i > 1; i --) {
            HttpContent c = (HttpContent) channel.readInbound();
            assertEquals(1, c.content().readableBytes());
            assertEquals(content[content.length - i], c.content().readByte());
            c.release();
        }

        LastHttpContent c = (LastHttpContent) channel.readInbound();
        assertEquals(1, c.content().readableBytes());
        assertEquals(content[content.length - 1], c.content().readByte());
        c.release();

        assertFalse(channel.finish());
        assertNull(channel.readInbound());
    }

    @Test
    public void testEmptyHeaderValue() {
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        String crlf = "\r\n";
        String request =  "GET /some/path HTTP/1.1" + crlf +
                "Host: localhost" + crlf +
                "EmptyHeader:" + crlf + crlf;
        channel.writeInbound(Unpooled.wrappedBuffer(request.getBytes(CharsetUtil.US_ASCII)));
        HttpRequest req = (HttpRequest) channel.readInbound();
        assertEquals("", req.headers().get("EmptyHeader"));
    }

    @Test
    public void testMultipleContentLengthHeaders() {
        String requestStr = "GET /some/path HTTP/1.1\r\n" +
                "Content-Length: 1\r\n" +
                "Content-Length: 0\r\n\r\n" +
                "b";
        testInvalidHeaders0(requestStr);
    }

    @Test
    public void testMultipleContentLengthHeaders2() {
        String requestStr = "GET /some/path HTTP/1.1\r\n" +
                "Content-Length: 1\r\n" +
                "Connection: close\r\n" +
                "Content-Length: 0\r\n\r\n" +
                "b";
        testInvalidHeaders0(requestStr);
    }

    @Test
    public void testContentLengthHeaderWithCommaValue() {
        String requestStr = "GET /some/path HTTP/1.1\r\n" +
                "Content-Length: 1,1\r\n\r\n" +
                "b";
        testInvalidHeaders0(requestStr);
    }

    @Test
    public void testMultipleContentLengthHeadersWithFolding() {
        String requestStr = "POST / HTTP/1.1\r\n" +
                "Host: example.com\r\n" +
                "Connection: close\r\n" +
                "Content-Length: 5\r\n" +
                "Content-Length:\r\n" +
                "\t6\r\n\r\n" +
                "123456";
        testInvalidHeaders0(requestStr);
    }

    @Test
    public void testChunkedNotLastInTransferEncoding() {
        String requestStr = "GET /some/path HTTP/1.1\r\n" +
                "Transfer-Encoding: chunked, identity\r\n" +
                "Content-Length: 1\r\n" +
                "Host: netty.io\r\n\r\n" +
                "a";
        testInvalidHeaders0(requestStr);
    }

    @Test
    public void testInvalidTransferEncodingFraming() {
        String[] invalidHeaders = {
                "Transfer-Encoding: chunked, identity\r\nContent-Length: 1\r\n",
                "Transfer-Encoding: chunked\r\nTransfer-Encoding: gzip\r\n",
                "Transfer-Encoding: chunked, gzip,\r\n",
                "Transfer-Encoding: chunked, xchunked\r\n",
                "Transfer-Encoding: gzip\r\n",
                "Transfer-Encoding: chunked gzip\r\nContent-Length: 1\r\n",
                "Transfer-Encoding: chunked, chunked\r\n",
                "Transfer-Encoding: chunked, gzip, chunked\r\n",
                "Transfer-Encoding: chunked\r\nTransfer-Encoding: chunked\r\n",
                "Transfer-Encoding: Chunked, , CHUNKED,\r\n",
                "Transfer-Encoding: chunked;foo=bar\r\n"
        };
        for (String headers : invalidHeaders) {
            testInvalidHeaders0("GET /some/path HTTP/1.1\r\n" + headers + "Host: netty.io\r\n\r\n");
        }
    }

    @Test
    public void testChunkedLastInMultiLineTransferEncoding() {
        String[] transferEncodingHeaders = {
                "Transfer-Encoding: gzip\r\nTransfer-Encoding: chunked\r\n",
                "Transfer-Encoding: gzip\r\nTransfer-Encoding: chunked,\r\n",
                "Transfer-Encoding: chunked\r\nTransfer-Encoding: , \t,\r\n"
        };
        for (String transferEncoding : transferEncodingHeaders) {
            String requestStr = "GET /some/path HTTP/1.1\r\n" +
                    transferEncoding +
                    "Host: netty.io\r\n\r\n" +
                    "0\r\n\r\n";
            EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
            assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));

            HttpRequest request = (HttpRequest) channel.readInbound();
            assertTrue(transferEncoding, request.getDecoderResult().isSuccess());
            assertEquals(2, request.headers().getAll(HttpHeaders.Names.TRANSFER_ENCODING).size());
            LastHttpContent content = (LastHttpContent) channel.readInbound();
            assertTrue(content.getDecoderResult().isSuccess());
            content.release();
            assertFalse(channel.finish());
        }
    }

    @Test
    public void testChunkedNotLastInTransferEncodingWithoutContentLength() {
        String requestStr = "POST / HTTP/1.1\r\n" +
                "Host: localhost\r\n" +
                "Transfer-Encoding: chunked, identity\r\n\r\n" +
                "0\r\n\r\n";
        testInvalidHeaders0(requestStr);
    }

    @Test
    public void testChunkedNotLastInTransferEncodingDoesNotAllowRequestSmuggling() {
        // According to the Content-Length the body holds the whole smuggled request, while according to the
        // (invalid) chunked framing the body ends right before it.
        String smuggled = "GET /smuggled HTTP/1.1\r\n" +
                "Host: localhost\r\n\r\n";
        String body = "0\r\n\r\n" + smuggled;
        assertEquals(48, body.length());
        String requestStr = "POST / HTTP/1.1\r\n" +
                "Host: localhost\r\n" +
                "Transfer-Encoding: chunked, identity\r\n" +
                "Content-Length: 48\r\n\r\n" +
                body;
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));

        HttpRequest request = (HttpRequest) channel.readInbound();
        assertTrue(request.getDecoderResult().isFailure());
        assertThat(request.getDecoderResult().cause(), instanceOf(IllegalArgumentException.class));
        assertEquals("chunked must be the last encoding present in the Transfer-Encoding header",
                request.getDecoderResult().cause().getMessage());
        assertNoFurtherRequestDecoded(channel);
        assertFalse(channel.finish());
    }

    @Test
    public void testInvalidChunkedTransferEncodingDoesNotAllowRequestSmuggling() {
        String[] transferEncodings = {
                "chunked, xchunked",
                "chunked\r\nTransfer-Encoding: xchunked",
                "chunked\r\nTransfer-Encoding: gzip",
                "chunked, chunked"
        };
        String smuggled = "GET /smuggled HTTP/1.1\r\n" +
                "Host: localhost\r\n\r\n";
        for (String transferEncoding : transferEncodings) {
            String requestStr = "POST / HTTP/1.1\r\n" +
                    "Host: localhost\r\n" +
                    "Transfer-Encoding: " + transferEncoding + "\r\n\r\n" +
                    "0\r\n\r\n" +
                    smuggled;
            EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
            assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));

            HttpRequest request = (HttpRequest) channel.readInbound();
            assertTrue(transferEncoding, request.getDecoderResult().isFailure());
            assertThat(request.getDecoderResult().cause(), instanceOf(IllegalArgumentException.class));
            assertNoFurtherRequestDecoded(channel);
            assertFalse(channel.finish());
        }
    }

    @Test
    public void testNonChunkedRequestTransferEncodingDoesNotFallBackToContentLength() {
        String[] transferEncodings = {
                "xchunked",
                "gzip",
                "chunked gzip",
                "chunked;foo=bar"
        };
        String smuggled = "GET /smuggled HTTP/1.1\r\n" +
                "Host: localhost\r\n\r\n";
        String chunkSizeLine = Integer.toHexString(smuggled.length()) + "\r\n";
        for (String transferEncoding : transferEncodings) {
            // According to the Content-Length the body only holds the chunk size line, which would make the
            // chunk data be decoded as a second request.
            String requestStr = "POST / HTTP/1.1\r\n" +
                    "Host: localhost\r\n" +
                    "Transfer-Encoding: " + transferEncoding + "\r\n" +
                    "Content-Length: " + chunkSizeLine.length() + "\r\n\r\n" +
                    chunkSizeLine +
                    smuggled + "\r\n" +
                    "0\r\n\r\n";
            EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
            assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));

            HttpRequest request = (HttpRequest) channel.readInbound();
            assertTrue(transferEncoding, request.getDecoderResult().isFailure());
            assertThat(request.getDecoderResult().cause(), instanceOf(IllegalArgumentException.class));
            assertNoFurtherRequestDecoded(channel);
            assertFalse(channel.finish());
        }
    }

    private static void assertNoFurtherRequestDecoded(EmbeddedChannel channel) {
        for (;;) {
            Object msg = channel.readInbound();
            if (msg == null) {
                break;
            }
            try {
                assertFalse("Unexpected request decoded: " + msg, msg instanceof HttpRequest);
            } finally {
                ReferenceCountUtil.release(msg);
            }
        }
    }

    // Regression: the chunked-must-be-last check was nested inside a getProtocolVersion() ==
    // HTTP_1_1 condition, so it was silently skipped for HTTP/1.0 when
    // useRfc9112TransferEncoding is disabled. See HttpObjectDecoder#readHeaders.
    @Test
    public void testChunkedNotLastInTransferEncodingHttp10WithRfc9112Disabled() {
        String requestStr = "GET /some/path HTTP/1.0\r\n" +
                "Transfer-Encoding: chunked, identity\r\n" +
                "Content-Length: 1\r\n" +
                "Host: netty.io\r\n\r\n" +
                "a";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder(false));
        assertTrue(channel.writeInbound(
                Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));
        HttpRequest request = (HttpRequest) channel.readInbound();
        assertThat(request.getDecoderResult().cause(), instanceOf(IllegalArgumentException.class));
        assertTrue("expected 'chunked must be last' to be enforced regardless of HTTP version "
                        + "when Transfer-Encoding is legitimately present (useRfc9112TransferEncoding=false)",
                request.getDecoderResult().isFailure());
        channel.finish();
    }

    // Companion to the test above: confirms the fix isn't tied to identity being a no-op
    // by using a real trailing encoding (gzip) instead.
    @Test
    public void testChunkedNotLastInTransferEncodingHttp10WithRfc9112DisabledNonNoOpEncoding() {
        String requestStr = "GET /some/path HTTP/1.0\r\n" +
                "Transfer-Encoding: chunked, gzip\r\n" +
                "Content-Length: 1\r\n" +
                "Host: netty.io\r\n\r\n" +
                "a";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder(false));
        assertTrue(channel.writeInbound(
                Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));
        HttpRequest request = (HttpRequest) channel.readInbound();
        assertThat(request.getDecoderResult().cause(), instanceOf(IllegalArgumentException.class));
        assertTrue("expected 'chunked must be last' to be enforced regardless of the specific "
                        + "trailing encoding value, matching the identity-trailing case above",
                request.getDecoderResult().isFailure());
        channel.finish();
    }

    @Test
    public void testChunkedLastInTransferEncodingIsAccepted() {
        String requestStr = "POST / HTTP/1.1\r\n" +
                "Host: localhost\r\n" +
                "Transfer-Encoding: gzip, chunked\r\n\r\n" +
                "0\r\n\r\n";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));

        HttpRequest request = (HttpRequest) channel.readInbound();
        assertTrue(request.getDecoderResult().isSuccess());
        LastHttpContent content = (LastHttpContent) channel.readInbound();
        assertTrue(content.getDecoderResult().isSuccess());
        content.release();
        assertNull(channel.readInbound());
        assertFalse(channel.finish());
    }

    @Test
    public void testTransferEncodingAndContentLengthHttp10DoesNotAllowRequestSmuggling() {
        // Content-Length says there is no body, while the chunked body carries "GPOST".
        String requestStr = "POST /api HTTP/1.0\r\n" +
                "Host: localhost\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "Content-Length: 0\r\n\r\n" +
                "5\r\n" +
                "GPOST\r\n" +
                "0\r\n\r\n";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));

        HttpRequest request = (HttpRequest) channel.readInbound();
        assertTrue(request.getDecoderResult().isFailure());
        assertThat(request.getDecoderResult().cause(), instanceOf(TransferEncodingNotAllowedException.class));
        for (;;) {
            Object msg = channel.readInbound();
            if (msg == null) {
                break;
            }
            try {
                assertFalse("Unexpected request decoded: " + msg, msg instanceof HttpRequest);
                if (msg instanceof HttpContent) {
                    assertFalse("Unexpected content decoded", ((HttpContent) msg).content().isReadable());
                }
            } finally {
                ReferenceCountUtil.release(msg);
            }
        }
        assertFalse(channel.finish());
    }

    @Test
    public void testChunkedNotLastInTransferEncodingSmuggling() {
        // The body is "0\r\n\r\n" according to the Content-Length, but the chunked terminator according to
        // the Transfer-Encoding. Either way the request must be rejected so that no request can be smuggled.
        String requestStr = "POST / HTTP/1.1\r\n" +
                "Host: example.com\r\n" +
                "Transfer-Encoding: chunked, identity\r\n" +
                "Content-Length: 5\r\n\r\n" +
                "0\r\n\r\n" +
                "GET /smuggled HTTP/1.1\r\n" +
                "Host: example.com\r\n\r\n";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));
        HttpRequest request = (HttpRequest) channel.readInbound();
        assertTrue(request.getDecoderResult().isFailure());
        assertTrue(request.getDecoderResult().cause() instanceof IllegalArgumentException);
        // The smuggled request must not be decoded.
        assertNull(channel.readInbound());
        assertFalse(channel.finish());
    }

    @Test
    public void testChunkedNotLastInMultipleTransferEncodingHeaders() {
        String requestStr = "POST / HTTP/1.1\r\n" +
                "Host: example.com\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "Transfer-Encoding: gzip\r\n\r\n" +
                "0\r\n\r\n";
        testInvalidHeaders0(requestStr);
    }

    @Test
    public void testChunkedNotLastInMultipleTransferEncodingHeadersSuffix() {
        String requestStr = "POST / HTTP/1.1\r\n" +
                "Host: example.com\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "Transfer-Encoding: xchunked\r\n\r\n" +
                "0\r\n\r\n";
        testInvalidHeaders0(requestStr);
    }

    @Test
    public void testChunkedLastInTransferEncoding() {
        testChunkedLastInTransferEncoding0("Transfer-Encoding: gzip, chunked\r\n");
        testChunkedLastInTransferEncoding0("Transfer-Encoding: gzip,CHUNKED\r\n");
        testChunkedLastInTransferEncoding0("Transfer-Encoding: gzip\r\nTransfer-Encoding: chunked\r\n");
    }

    private static void testChunkedLastInTransferEncoding0(String transferEncoding) {
        String requestStr = "POST / HTTP/1.1\r\n" +
                "Host: example.com\r\n" +
                transferEncoding + "\r\n" +
                "1\r\n" +
                "a\r\n" +
                "0\r\n\r\n";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));
        HttpRequest request = (HttpRequest) channel.readInbound();
        assertFalse(request.getDecoderResult().isFailure());
        HttpContent content = (HttpContent) channel.readInbound();
        assertFalse(content.getDecoderResult().isFailure());
        assertEquals("a", content.content().toString(CharsetUtil.US_ASCII));
        content.release();
        LastHttpContent last = (LastHttpContent) channel.readInbound();
        assertFalse(last.getDecoderResult().isFailure());
        last.release();
        assertNull(channel.readInbound());
        assertFalse(channel.finish());
    }

    @Test
    public void testContentLengthHeaderAndChunkedHttp11() {
        String requestStr = "POST / HTTP/1.1\r\n" +
                "Host: example.com\r\n" +
                "Connection: close\r\n" +
                "Content-Length: 5\r\n" +
                "Transfer-Encoding: chunked\r\n\r\n" +
                "0\r\n\r\n";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));
        HttpRequest request = (HttpRequest) channel.readInbound();
        assertTrue(request.getDecoderResult().isFailure());
        assertThat(request.getDecoderResult().cause(), instanceOf(ContentLengthNotAllowedException.class));
        assertFalse(channel.finish());
    }

    @Test
    public void testContentLengthHeaderAndChunkedHttp11RFC7230() {
        String requestStr = "POST / HTTP/1.1\r\n" +
                "Host: example.com\r\n" +
                "Content-Length: 5\r\n" +
                "Transfer-Encoding: chunked\r\n\r\n" +
                "0\r\n\r\n";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder(false));
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));
        HttpRequest request = (HttpRequest) channel.readInbound();
        assertFalse(request.getDecoderResult().isFailure());
        assertTrue(request.headers().names().contains("Transfer-Encoding"));
        assertTrue(request.headers().contains("Transfer-Encoding", "chunked", false));
        assertFalse(request.headers().contains("Content-Length"));
        assertEquals("close", request.headers().get("Connection"));
        LastHttpContent c = (LastHttpContent) channel.readInbound();
        c.release();
        assertFalse(channel.finish());
    }

    @Test
    public void testContentLengthHeaderAndChunkedHttp10() {
        String requestStr = "POST / HTTP/1.0\r\n" +
                "Host: example.com\r\n" +
                "Connection: close\r\n" +
                "Content-Length: 5\r\n" +
                "Transfer-Encoding: chunked\r\n\r\n" +
                "0\r\n\r\n";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));
        HttpRequest request = (HttpRequest) channel.readInbound();
        assertTrue(request.getDecoderResult().isFailure());
        assertThat(request.getDecoderResult().cause(), instanceOf(TransferEncodingNotAllowedException.class));
        assertFalse(channel.finish());
    }

    @Test
    public void testContentLengthHeaderAndChunkedHttp10Smuggling() {
        // Content-Length says there is no body, while the chunked body carries a second request.
        String smuggled = "GET /smuggled HTTP/1.0\r\n" +
                "Host: example.com\r\n\r\n";
        String requestStr = "POST / HTTP/1.0\r\n" +
                "Host: example.com\r\n" +
                "Content-Length: 0\r\n" +
                "Transfer-Encoding: chunked\r\n\r\n" +
                Integer.toHexString(smuggled.length()) + "\r\n" +
                smuggled + "\r\n" +
                "0\r\n\r\n";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));
        HttpRequest request = (HttpRequest) channel.readInbound();
        assertTrue(request.getDecoderResult().isFailure());
        assertThat(request.getDecoderResult().cause(), instanceOf(TransferEncodingNotAllowedException.class));
        assertNull(channel.readInbound());
        assertFalse(channel.finish());
    }

    @Test
    public void testTransferEncodingHttp10() {
        String requestStr = "POST / HTTP/1.0\r\n" +
                "Host: example.com\r\n" +
                "Transfer-Encoding: chunked\r\n\r\n" +
                "0\r\n\r\n";
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));
        HttpRequest request = (HttpRequest) channel.readInbound();
        assertTrue(request.getDecoderResult().isFailure());
        assertThat(request.getDecoderResult().cause(), instanceOf(TransferEncodingNotAllowedException.class));
        assertFalse(channel.finish());
    }

    private static void testInvalidHeaders0(String requestStr) {
        EmbeddedChannel channel = new EmbeddedChannel(new HttpRequestDecoder());
        assertTrue(channel.writeInbound(Unpooled.copiedBuffer(requestStr, CharsetUtil.US_ASCII)));
        HttpRequest request = (HttpRequest) channel.readInbound();
        assertTrue(request.getDecoderResult().isFailure());
        assertTrue(request.getDecoderResult().cause() instanceof IllegalArgumentException);
        assertFalse(channel.finish());
    }
}
