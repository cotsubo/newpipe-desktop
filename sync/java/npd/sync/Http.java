package npd.sync;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * A minimal HTTP/1.1 POST over a plain socket. (Android refuses plain-HTTP connections through
 * its HTTP clients for apps that do not opt in for every address; sync talks only to the Mac on
 * the home network and seals every message itself, see {@link Crypto}.)
 */
public final class Http {
    private Http() {
    }

    public static final class Reply {
        public final int status;
        public final byte[] body;

        Reply(final int status, final byte[] body) {
            this.status = status;
            this.body = body;
        }

        public String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    public static Reply post(final String host, final int port, final String path, final byte[] body,
                             final int connectTimeoutMs, final int readTimeoutMs) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            s.setSoTimeout(readTimeoutMs);
            final OutputStream out = s.getOutputStream();
            final String hostHeader = host.contains(":") ? "[" + host + "]" : host;
            out.write(("POST " + path + " HTTP/1.1\r\nHost: " + hostHeader + ":" + port
                    + "\r\nContent-Type: application/json\r\nContent-Length: " + body.length
                    + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
            final InputStream in = s.getInputStream();
            final String status = line(in);
            final String[] parts = status.split(" ", 3);
            if (parts.length < 2 || !parts[0].startsWith("HTTP/")) {
                throw new IOException("Not an HTTP reply: " + status);
            }
            final int code = Integer.parseInt(parts[1]);
            long length = -1;
            boolean chunked = false;
            for (String h = line(in); !h.isEmpty(); h = line(in)) {
                final int c = h.indexOf(':');
                if (c < 0) {
                    continue;
                }
                final String name = h.substring(0, c).trim().toLowerCase(Locale.ROOT);
                final String value = h.substring(c + 1).trim();
                if (name.equals("content-length")) {
                    length = Long.parseLong(value);
                } else if (name.equals("transfer-encoding") && value.toLowerCase(Locale.ROOT).contains("chunked")) {
                    chunked = true;
                }
            }
            final byte[] data = chunked ? chunked(in) : length >= 0 ? exactly(in, length) : rest(in);
            return new Reply(code, data);
        }
    }

    private static String line(final InputStream in) throws IOException {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int c = in.read(); c != '\n'; c = in.read()) {
            if (c < 0) {
                if (b.size() == 0) {
                    throw new IOException("Connection closed");
                }
                break;
            }
            if (c != '\r') {
                b.write(c);
            }
            if (b.size() > 16384) {
                throw new IOException("Header line too long");
            }
        }
        return b.toString("ISO-8859-1");
    }

    private static byte[] exactly(final InputStream in, final long n) throws IOException {
        if (n > 64L << 20) {
            throw new IOException("Reply too large");
        }
        final byte[] b = new byte[(int) n];
        int off = 0;
        while (off < b.length) {
            final int r = in.read(b, off, b.length - off);
            if (r < 0) {
                throw new IOException("Reply cut short");
            }
            off += r;
        }
        return b;
    }

    private static byte[] rest(final InputStream in) throws IOException {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        final byte[] buf = new byte[16384];
        for (int r = in.read(buf); r >= 0; r = in.read(buf)) {
            b.write(buf, 0, r);
            if (b.size() > 64 << 20) {
                throw new IOException("Reply too large");
            }
        }
        return b.toByteArray();
    }

    private static byte[] chunked(final InputStream in) throws IOException {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (true) {
            final String sizeLine = line(in);
            final int semi = sizeLine.indexOf(';');
            final long size = Long.parseLong((semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim(), 16);
            if (size == 0) {
                for (String t = line(in); !t.isEmpty(); t = line(in)) {
                    // trailers
                }
                return b.toByteArray();
            }
            b.write(exactly(in, size));
            line(in);
            if (b.size() > 64 << 20) {
                throw new IOException("Reply too large");
            }
        }
    }
}
