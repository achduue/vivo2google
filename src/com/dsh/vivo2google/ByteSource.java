package com.dsh.vivo2google;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Random access over a file-like source.
 *
 * Kept as an interface so the byte-level builder can be exercised on a plain JVM against
 * real camera files, without an Android device in the loop: the container layout is the
 * part most worth testing exhaustively, and it is pure byte arithmetic.
 */
interface ByteSource extends java.io.Closeable {

    long size();

    void readFully(long offset, byte[] destination, int length) throws IOException;

    byte[] read(long offset, int length) throws IOException;

    void copyTo(long offset, long length, OutputStream output) throws IOException;

    @Override
    void close();
}
