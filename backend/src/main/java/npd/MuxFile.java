package npd;

import org.schabi.newpipe.streams.io.SharpStream;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;

/**
 * A file for NewPipe's muxers (they read and write through {@link SharpStream}). Opened either to
 * read (buffered, with seeking) or to write (buffered; seeking flushes first).
 */
final class MuxFile extends SharpStream {
    private static final int BUFFER = 256 * 1024;

    private final RandomAccessFile file;
    private final boolean writing;
    private final byte[] buf = new byte[BUFFER];
    private int bufPos;   // reading: next byte in buf; writing: bytes waiting in buf
    private int bufLen;   // reading: bytes in buf
    private boolean closed;

    private MuxFile(final Path path, final boolean writing) throws IOException {
        this.file = new RandomAccessFile(path.toFile(), writing ? "rw" : "r");
        this.writing = writing;
        if (writing) {
            file.setLength(0);
        }
    }

    static MuxFile read(final Path path) throws IOException {
        return new MuxFile(path, false);
    }

    static MuxFile write(final Path path) throws IOException {
        return new MuxFile(path, true);
    }

    // ---- reading

    @Override
    public int read() throws IOException {
        if (bufPos >= bufLen && !fill()) {
            return -1;
        }
        return buf[bufPos++] & 0xFF;
    }

    @Override
    public int read(final byte[] buffer) throws IOException {
        return read(buffer, 0, buffer.length);
    }

    /**
     * Reads {@code count} bytes, fewer only at the end of the file: NewPipe's readers take a short
     * read for the end (a large video sample then fails with "EOF reached while reading a sample").
     */
    @Override
    public int read(final byte[] buffer, final int offset, final int count) throws IOException {
        if (count == 0) {
            return 0;
        }
        int done = 0;
        while (done < count) {
            if (bufPos >= bufLen) {
                if (count - done >= BUFFER) {
                    final int n = file.read(buffer, offset + done, count - done);   // big reads skip the buffer
                    if (n <= 0) {
                        break;
                    }
                    done += n;
                    continue;
                }
                if (!fill()) {
                    break;
                }
            }
            final int n = Math.min(count - done, bufLen - bufPos);
            System.arraycopy(buf, bufPos, buffer, offset + done, n);
            bufPos += n;
            done += n;
        }
        return done == 0 ? -1 : done;
    }

    private boolean fill() throws IOException {
        final int n = file.read(buf, 0, BUFFER);
        bufPos = 0;
        bufLen = Math.max(0, n);
        return n > 0;
    }

    @Override
    public long skip(final long amount) throws IOException {
        if (amount <= 0) {
            return 0;
        }
        final long here = position();
        // a writer may skip past the end to leave room it fills in later
        final long target = writing ? here + amount : Math.min(file.length(), here + amount);
        seek(target);
        return target - here;
    }

    @Override
    public long available() {
        try {
            return file.length() - position();
        } catch (final IOException e) {
            return 0;
        }
    }

    @Override
    public void rewind() throws IOException {
        seek(0);
    }

    private long position() throws IOException {
        return writing ? file.getFilePointer() + bufPos : file.getFilePointer() - (bufLen - bufPos);
    }

    @Override
    public void seek(final long offset) throws IOException {
        if (writing) {
            flush();
        } else {
            bufPos = 0;
            bufLen = 0;
        }
        file.seek(offset);
    }

    @Override
    public long length() throws IOException {
        if (writing) {
            flush();
        }
        return file.length();
    }

    @Override
    public void setLength(final long length) throws IOException {
        flush();
        file.setLength(length);
    }

    // ---- writing

    @Override
    public void write(final byte value) throws IOException {
        if (bufPos == BUFFER) {
            flush();
        }
        buf[bufPos++] = value;
    }

    @Override
    public void write(final byte[] buffer) throws IOException {
        write(buffer, 0, buffer.length);
    }

    @Override
    public void write(final byte[] buffer, final int offset, final int count) throws IOException {
        if (count >= BUFFER) {
            flush();
            file.write(buffer, offset, count);
            return;
        }
        if (bufPos + count > BUFFER) {
            flush();
        }
        System.arraycopy(buffer, offset, buf, bufPos, count);
        bufPos += count;
    }

    @Override
    public void flush() throws IOException {
        if (writing && bufPos > 0) {
            file.write(buf, 0, bufPos);
            bufPos = 0;
        }
    }

    // ---- what this stream can do

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            flush();
            file.close();
        } catch (final IOException ignored) {
            // the muxer has already finished or failed
        }
    }

    @Override
    public boolean canRewind() {
        return true;
    }

    @Override
    public boolean canRead() {
        return !writing;
    }

    @Override
    public boolean canWrite() {
        return writing;
    }

    @Override
    public boolean canSetLength() {
        return writing;
    }

    @Override
    public boolean canSeek() {
        return true;
    }
}
