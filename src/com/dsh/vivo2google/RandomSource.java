package com.dsh.vivo2google;

import android.content.ContentResolver;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * Random access over a content URI.
 *
 * A photo picker URI is backed by a real file often enough that a descriptor is worth
 * trying first: the whole conversion needs seeks (JPEG segments, the MP4 box chain, the
 * live-photo id near EOF), and re-opening plus skipping would turn a 3 MB photo into tens
 * of megabytes of discarded reads. Providers that cannot hand out a seekable descriptor
 * fall back to buffering the file; those are the exception, and the images they carry are
 * bounded by what a camera wrote.
 */
final class RandomSource implements ByteSource, Closeable {

    private final FileInputStream stream;
    private final FileChannel channel;
    private final byte[] buffer;
    private final long size;

    private RandomSource(FileInputStream stream, FileChannel channel, byte[] buffer, long size) {
        this.stream = stream;
        this.channel = channel;
        this.buffer = buffer;
        this.size = size;
    }

    static RandomSource open(ContentResolver resolver, Uri uri) throws IOException {
        try {
            android.os.ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "r");
            if (descriptor != null) {
                long stat = descriptor.getStatSize();
                // AutoCloseInputStream takes ownership of the descriptor. Wrapping the raw
                // FileDescriptor instead leaves the ParcelFileDescriptor unreferenced, and
                // its finalizer closes the fd behind the stream's back — which surfaces as
                // "Bad file descriptor" part-way through a conversion, once the GC runs.
                FileInputStream input =
                        new android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor);
                FileChannel ch = input.getChannel();
                if (stat > 0 && ch != null) {
                    return new RandomSource(input, ch, null, stat);
                }
                input.close();
            }
        } catch (IOException | RuntimeException ignored) {
            // fall through to the buffered path
        }

        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IOException("无法打开文件");
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
            byte[] chunk = new byte[64 * 1024];
            int count;
            while ((count = input.read(chunk)) != -1) out.write(chunk, 0, count);
            byte[] data = out.toByteArray();
            if (data.length == 0) throw new IOException("文件为空");
            return new RandomSource(null, null, data, data.length);
        }
    }

    @Override
    public long size() {
        return size;
    }

    @Override
    public void readFully(long offset, byte[] destination, int length) throws IOException {
        if (offset < 0 || length < 0 || offset + length > size) {
            throw new IOException("读取越界");
        }
        if (buffer != null) {
            System.arraycopy(buffer, (int) offset, destination, 0, length);
            return;
        }
        synchronized (this) {
            channel.position(offset);
            ByteBuffer view = ByteBuffer.wrap(destination, 0, length);
            while (view.hasRemaining()) {
                if (channel.read(view) < 0) throw new IOException("文件读取不完整");
            }
        }
    }

    @Override
    public byte[] read(long offset, int length) throws IOException {
        int safe = (int) Math.max(0, Math.min(length, size - offset));
        if (safe <= 0) return new byte[0];
        byte[] out = new byte[safe];
        readFully(offset, out, safe);
        return out;
    }

    /** Copies [length] bytes starting at [offset] to [out]. */
    @Override
    public void copyTo(long offset, long length, java.io.OutputStream out) throws IOException {
        byte[] chunk = new byte[64 * 1024];
        long done = 0;
        while (done < length) {
            int want = (int) Math.min(chunk.length, length - done);
            readFully(offset + done, chunk, want);
            out.write(chunk, 0, want);
            done += want;
        }
    }

    @Override
    public void close() {
        try {
            if (stream != null) stream.close();
        } catch (IOException ignored) {
        }
    }
}
