package com.dsh.vivo2google;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;

/**
 * Runs the app's container builder against real files on a plain JVM.
 *
 * Not part of the APK: it exists so the byte layout can be verified without installing
 * anything, which is how the XMP lengths and trailer offsets below were checked against a
 * reference implementation that Google Photos is known to accept.
 */
public final class Harness {

    static final class FileSource implements ByteSource, java.io.Closeable {
        private final RandomAccessFile file;
        private final long size;

        FileSource(String path) throws IOException {
            this.file = new RandomAccessFile(new File(path), "r");
            this.size = file.length();
        }

        @Override
        public long size() {
            return size;
        }

        @Override
        public void readFully(long offset, byte[] destination, int length) throws IOException {
            if (offset < 0 || length < 0 || offset + length > size) {
                throw new IOException("read out of bounds");
            }
            file.seek(offset);
            file.readFully(destination, 0, length);
        }

        @Override
        public byte[] read(long offset, int length) throws IOException {
            int safe = (int) Math.max(0, Math.min(length, size - offset));
            if (safe <= 0) return new byte[0];
            byte[] out = new byte[safe];
            readFully(offset, out, safe);
            return out;
        }

        @Override
        public void copyTo(long offset, long length, OutputStream output) throws IOException {
            byte[] chunk = new byte[64 * 1024];
            long done = 0;
            while (done < length) {
                int want = (int) Math.min(chunk.length, length - done);
                readFully(offset + done, chunk, want);
                output.write(chunk, 0, want);
                done += want;
            }
        }

        @Override
        public void close() {
            try {
                file.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("usage: pair <jpg> <mp4> <out> | embedded <jpg> <out> | detect <jpg>");
            return;
        }
        switch (args[0]) {
            case "pair": {
                try (FileSource still = new FileSource(args[1]);
                     FileSource clip = new FileSource(args[2]);
                     OutputStream out = new BufferedOutputStream(
                             new FileOutputStream(args[3]), 1 << 16)) {
                    long clipLength = MotionPhotoBuilder.clipLength(clip, 0, clip.size());
                    long written = MotionPhotoBuilder.build(
                            still, still.size(), clip, 0, clipLength, out);
                    System.out.println("clip=" + clipLength + " written=" + written);
                }
                break;
            }
            case "embedded": {
                try (FileSource source = new FileSource(args[1]);
                     OutputStream out = new BufferedOutputStream(
                             new FileOutputStream(args[2]), 1 << 16)) {
                    long offset = MotionPhotoBuilder.embeddedVideoOffset(source, source.size());
                    if (offset <= 0) {
                        throw new IllegalStateException("not an embedded motion photo");
                    }
                    long clipLength = MotionPhotoBuilder.clipLength(
                            source, offset, source.size() - offset);
                    long written = MotionPhotoBuilder.build(
                            source, offset, source, offset, clipLength, out);
                    System.out.println("offset=" + offset + " clip=" + clipLength
                            + " written=" + written);
                }
                break;
            }
            case "detect": {
                try (FileSource source = new FileSource(args[1])) {
                    System.out.println("size=" + source.size()
                            + " id=" + MotionPhotoBuilder.livePhotoId(source)
                            + " embedded=" + MotionPhotoBuilder.embeddedVideoOffset(
                            source, source.size()));
                }
                break;
            }
            default:
                throw new IllegalArgumentException("unknown mode " + args[0]);
        }
    }
}
