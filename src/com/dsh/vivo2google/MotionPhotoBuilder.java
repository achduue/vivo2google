package com.dsh.vivo2google;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds the single-file Motion Photo container this app writes.
 *
 * The layout is the one MotionPhoto2 (PetrVys) produces and Google Photos accepts, which is
 * what the earlier desktop script (`vivo-motion-photo-to-google`, mux_v2_motionphoto2.py)
 * proved on this same material:
 *
 * <pre>
 *   [JPEG, with the XMP packet below]
 *   [24-byte MotionPhoto_Data tag header]
 *   [MP4 clip, vivo's trailing uuid box removed]
 *   [31-byte MotionPhoto_Version block]
 *   [44-byte SEFH trailer ("SEFT")]
 * </pre>
 *
 * The XMP declares `Item:Length` of the video item as clip length + 31 + 44 — i.e. the clip
 * plus the Samsung-style trailer that follows it — and `Item:Padding="24"` on the primary
 * item, which is the width of the tag header in front of the clip. Readers locate the clip
 * as `fileSize - videoLength`; that lands exactly on the first clip byte.
 *
 * Two things are deliberately absent. No gain-map item: the source JPEG's bytes after its
 * primary image are kept verbatim, and declaring a length for a block whose layout was not
 * parsed is what corrupts Ultra HDR photos. No source XMP merge either: vivo pair JPEGs
 * often carry no packet at all, and the ones that do describe the vendor's own pairing,
 * which is exactly what has to go.
 */
final class MotionPhotoBuilder {

    private static final byte[] XMP_IDENTIFIER =
            "http://ns.adobe.com/xap/1.0/\u0000".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] EXIF_IDENTIFIER =
            new byte[]{'E', 'x', 'i', 'f', 0, 0};

    /** Header in front of the clip. Also what the primary item's Padding declares. */
    private static final int MP_DATA_HEADER = 24;
    /** MotionPhoto_Version block after the clip. */
    private static final int VERSION_BLOCK = 31;
    /** SEFH trailer ("SEFH" … "SEFT"). */
    private static final int SEFH_BLOCK = 44;
    private static final int TRAILER = VERSION_BLOCK + SEFH_BLOCK;

    private static final byte[] SAMSUNG_TAG_MP_DATA = {0x00, 0x00, 0x30, 0x0A};
    private static final byte[] SAMSUNG_TAG_MP_VERSION = {0x00, 0x00, 0x31, 0x0A};

    private static final String[] VIVO_TAIL_MARKERS = {
            "cameralbum", "vivo{", "vivoMediaExtInfo",
    };

    /**
     * The pair id vivo stamps into both halves.
     *
     * NOT hex: current cameras write ids like `-1785914718VXgCAq7g000000000` — a sign, a
     * decimal, then a base64-ish tail. An `[0-9a-f]+` pattern silently fails on those and
     * takes the id-based pairing along with it, so the value is captured verbatim up to the
     * closing quote.
     */
    private static final Pattern LIVEPHOTO_ID =
            Pattern.compile("\"com\\.android\\.camera\\.livephoto\"\\s*:\\s*\"([^\"]+)\"");

    private MotionPhotoBuilder() {
    }

    /** One XMP APP1 segment of a JPEG, as file offsets. */
    static final class Segment {
        final long start;
        final long end;

        Segment(long start, long end) {
            this.start = start;
            this.end = end;
        }
    }

    /** What the JPEG head says: where Exif ends and which APP1s carry XMP. */
    static final class JpegLayout {
        long exifEnd = 2;
        final List<Segment> xmp = new ArrayList<>();
    }

    /**
     * Walks the marker segments before the image data.
     *
     * [limit] is the usable end of the file, which for an already-embedded motion photo is
     * the clip's start: scanning past it would look for segments inside MP4 bytes.
     */
    static JpegLayout scanJpeg(ByteSource source, long limit) throws IOException {
        JpegLayout layout = new JpegLayout();
        int window = (int) Math.min(limit, 512 * 1024);
        byte[] head = source.read(0, window);
        if (head.length < 4 || (head[0] & 0xFF) != 0xFF || (head[1] & 0xFF) != 0xD8) {
            return layout;
        }
        int position = 2;
        while (position + 4 <= head.length) {
            if ((head[position] & 0xFF) != 0xFF) break;
            int marker = head[position + 1] & 0xFF;
            if (marker == 0xD9 || marker == 0xDA) break;
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                position += 2;
                continue;
            }
            int length = ((head[position + 2] & 0xFF) << 8) | (head[position + 3] & 0xFF);
            if (length < 2) break;
            long segmentEnd = (long) position + 2 + length;
            if (marker == 0xE1) {
                if (startsWith(head, position + 4, XMP_IDENTIFIER)) {
                    layout.xmp.add(new Segment(position, segmentEnd));
                } else if (startsWith(head, position + 4, EXIF_IDENTIFIER)) {
                    layout.exifEnd = segmentEnd;
                }
            }
            if (segmentEnd > head.length) break;
            position = (int) segmentEnd;
        }
        return layout;
    }

    /**
     * Byte length of the clip to keep, dropping vivo's private trailer.
     *
     * The trailer is a top-level `uuid` box at EOF whose payload names the vivo gallery
     * (`cameralbum`, `vivo{`, `vivoMediaExtInfo`). It is what makes Google Photos spin on a
     * naively appended clip, and the embedded form of a vivo photo ends with the same kind
     * of box for the same reason. Trailing bytes that are not part of the box chain are
     * dropped too: only complete boxes are safe to append.
     */
    static long clipLength(ByteSource source, long start, long size) throws IOException {
        long available = size;
        if (available <= 0) return 0;
        List<long[]> boxes = new ArrayList<>();
        long position = start;
        long end = start + available;
        byte[] header = new byte[16];
        while (position + 8 <= end) {
            int want = (int) Math.min(16, end - position);
            source.readFully(position, header, want);
            long boxSize = u32(header, 0);
            int headerSize = 8;
            if (boxSize == 1) {
                if (want < 16) break;
                boxSize = u64(header, 8);
                headerSize = 16;
            } else if (boxSize == 0) {
                boxSize = end - position;
            }
            if (boxSize < headerSize || position + boxSize > end) break;
            boxes.add(new long[]{position, boxSize});
            position += boxSize;
        }
        if (boxes.isEmpty()) return available;

        long kept = boxes.get(boxes.size() - 1)[0] + boxes.get(boxes.size() - 1)[1];
        // Anything the box walk could not account for is vendor junk, not video.
        if (position < end) kept = position;

        while (!boxes.isEmpty()) {
            long[] last = boxes.get(boxes.size() - 1);
            long offset = last[0];
            long length = last[1];
            if (offset + length != kept) break;
            if (!isVivoUuidBox(source, offset, length)) break;
            kept = offset;
            boxes.remove(boxes.size() - 1);
        }
        return kept - start;
    }

    private static boolean isVivoUuidBox(ByteSource source, long offset, long length)
            throws IOException {
        if (length < 8 || length > 64 * 1024) return false;
        byte[] head = source.read(offset, (int) Math.min(length, 64));
        if (head.length < 8) return false;
        if (!"uuid".equals(new String(head, 4, 4, StandardCharsets.ISO_8859_1))) return false;
        byte[] body = source.read(offset, (int) Math.min(length, 4096));
        String text = new String(body, StandardCharsets.ISO_8859_1);
        for (String marker : VIVO_TAIL_MARKERS) {
            if (text.contains(marker)) return true;
        }
        return false;
    }

    /**
     * Offset of the video inside an already-embedded vivo motion photo, or -1.
     *
     * vivo writes the video length in the XMP item whose semantic is `MotionPhoto`, and the
     * vendor's own gallery reads the same number. The bytes are only trusted after checking
     * that an MP4 `ftyp` box really starts there.
     */
    static long embeddedVideoOffset(ByteSource source, long size) throws IOException {
        JpegLayout layout = scanJpeg(source, size);
        if (layout.xmp.isEmpty()) return -1;
        Segment first = layout.xmp.get(0);
        if (first.end - first.start > 128 * 1024) return -1;
        byte[] segment = source.read(first.start, (int) (first.end - first.start));
        String packet = new String(segment, StandardCharsets.UTF_8);
        long videoLength = declaredVideoLength(packet);
        if (videoLength <= 16 || videoLength >= size) return -1;
        long offset = size - videoLength;
        byte[] probe = source.read(offset, 12);
        if (probe.length < 8) return -1;
        if (!"ftyp".equals(new String(probe, 4, 4, StandardCharsets.ISO_8859_1))) return -1;
        return offset;
    }

    /**
     * Reads the video item's declared byte length out of an XMP packet.
     *
     * The item that declares `video/mp4` (or the `MotionPhoto` semantic) is the one that
     * counts; a gain-map item carries a length too, and using that number would cut the
     * photo at the wrong byte. Only if no item can be paired with its own attributes does
     * this fall back to the last declared length, which is the shape vivo's own writer
     * produces.
     */
    static long declaredVideoLength(String packet) {
        long fallback = -1;
        int itemStart = 0;
        while (true) {
            int tag = packet.indexOf("<Container:Item", itemStart);
            if (tag < 0) break;
            int tagEnd = packet.indexOf('>', tag);
            if (tagEnd < 0) break;
            String attributes = packet.substring(tag, tagEnd);
            itemStart = tagEnd;
            long length = attributeLong(attributes, "Item:Length");
            if (length <= 0) continue;
            fallback = length;
            if (attributes.contains("MotionPhoto") || attributes.contains("video/")) {
                return length;
            }
        }
        return fallback;
    }

    private static long attributeLong(String attributes, String name) {
        int at = attributes.indexOf(name + "=\"");
        if (at < 0) return -1;
        int from = at + name.length() + 2;
        int to = attributes.indexOf('"', from);
        if (to < 0) return -1;
        try {
            return Long.parseLong(attributes.substring(from, to).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** The live-photo pairing id vivo appends to both halves of a pair, or null. */
    static String livePhotoId(ByteSource source) {
        try {
            long size = source.size();
            int window = (int) Math.min(size, 8192);
            byte[] tail = source.read(size - window, window);
            Matcher matcher = LIVEPHOTO_ID.matcher(new String(tail, StandardCharsets.ISO_8859_1));
            String found = null;
            while (matcher.find()) found = matcher.group(1);
            return found;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Writes the merged motion photo.
     *
     * [stillEnd] is where the image half ends — the whole JPEG for a paired photo, the
     * clip's start for an already-embedded one. [clipLength] must come from
     * [clipLength], because the declared video length and the trailer depend on it.
     */
    static long build(ByteSource still, long stillEnd, ByteSource clip, long clipStart,
                      long clipLength, OutputStream out) throws IOException {
        if (clipLength <= 0) throw new IOException("视频段为空");
        JpegLayout layout = scanJpeg(still, stillEnd);
        int videoItemLength = (int) (clipLength + TRAILER);
        byte[] packet = xmpPacket(videoItemLength);
        byte[] app1 = xmpApp1(packet);

        long written = 0;
        if (layout.xmp.isEmpty()) {
            written += copy(still, 0, layout.exifEnd, out);
            out.write(app1);
            written += app1.length;
            written += copy(still, layout.exifEnd, stillEnd - layout.exifEnd, out);
        } else {
            Segment first = layout.xmp.get(0);
            written += copy(still, 0, first.start, out);
            out.write(app1);
            written += app1.length;
            long cursor = first.end;
            for (int i = 1; i < layout.xmp.size(); i++) {
                Segment other = layout.xmp.get(i);
                written += copy(still, cursor, other.start - cursor, out);
                cursor = other.end;
            }
            written += copy(still, cursor, stillEnd - cursor, out);
        }

        out.write(motionPhotoDataHeader());
        written += MP_DATA_HEADER;
        written += copy(clip, clipStart, clipLength, out);
        out.write(versionBlock());
        written += VERSION_BLOCK;
        out.write(sefh((int) clipLength));
        written += SEFH_BLOCK;
        return written;
    }

    private static byte[] motionPhotoDataHeader() {
        byte[] out = new byte[MP_DATA_HEADER];
        System.arraycopy(SAMSUNG_TAG_MP_DATA, 0, out, 0, 4);
        putIntLe(out, 4, 16);
        byte[] name = "MotionPhoto_Data".getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(name, 0, out, 8, name.length);
        return out;
    }

    private static byte[] versionBlock() {
        byte[] out = new byte[VERSION_BLOCK];
        System.arraycopy(SAMSUNG_TAG_MP_VERSION, 0, out, 0, 4);
        putIntLe(out, 4, 19);
        byte[] name = "MotionPhoto_Version".getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(name, 0, out, 8, name.length);
        byte[] value = "mpv3".getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(value, 0, out, 8 + name.length, value.length);
        return out;
    }

    /**
     * The Samsung SEFH trailer MotionPhoto2 writes after the clip.
     *
     * Google Photos accepts the container with this present and does not when it is absent
     * on vivo material, which is why the desktop tool switched to this shape. The offsets
     * are copied from that implementation rather than derived from a spec: they describe
     * positions inside the trailer itself and nothing observable is known to read them, so
     * matching a known-accepted file beats inventing a cleaner number.
     */
    private static byte[] sefh(int clipLength) {
        byte[] out = new byte[SEFH_BLOCK];
        int at = 0;
        out[at++] = 'S';
        out[at++] = 'E';
        out[at++] = 'F';
        out[at++] = 'H';
        putIntLe(out, at, 107);
        at += 4;
        putIntLe(out, at, 2);
        at += 4;
        System.arraycopy(SAMSUNG_TAG_MP_DATA, 0, out, at, 4);
        at += 4;
        putIntLe(out, at, MP_DATA_HEADER + clipLength + VERSION_BLOCK);
        at += 4;
        putIntLe(out, at, MP_DATA_HEADER + clipLength);
        at += 4;
        System.arraycopy(SAMSUNG_TAG_MP_VERSION, 0, out, at, 4);
        at += 4;
        putIntLe(out, at, VERSION_BLOCK);
        at += 4;
        putIntLe(out, at, VERSION_BLOCK);
        at += 4;
        putIntLe(out, at, 36);
        at += 4;
        out[at++] = 'S';
        out[at++] = 'E';
        out[at++] = 'F';
        out[at] = 'T';
        return out;
    }

    static byte[] xmpPacket(int videoItemLength) {
        String packet =
                "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>"
                        + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
                        + "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                        + "<rdf:Description rdf:about=\"\""
                        + " xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\""
                        + " xmlns:Container=\"http://ns.google.com/photos/1.0/container/\""
                        + " xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\""
                        + " GCamera:MotionPhoto=\"1\""
                        + " GCamera:MotionPhotoVersion=\"1\""
                        + " GCamera:MotionPhotoPresentationTimestampUs=\"-1\">"
                        + "<Container:Directory><rdf:Seq>"
                        + "<rdf:li rdf:parseType=\"Resource\">"
                        + "<Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\""
                        + " Item:Length=\"0\" Item:Padding=\"" + MP_DATA_HEADER + "\"/>"
                        + "</rdf:li>"
                        + "<rdf:li rdf:parseType=\"Resource\">"
                        + "<Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\""
                        + " Item:Length=\"" + videoItemLength + "\" Item:Padding=\"0\"/>"
                        + "</rdf:li></rdf:Seq></Container:Directory></rdf:Description>"
                        + "</rdf:RDF></x:xmpmeta>"
                        + "<?xpacket end=\"w\"?>";
        return packet.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] xmpApp1(byte[] packet) throws IOException {
        int length = XMP_IDENTIFIER.length + packet.length + 2;
        if (length > 0xFFFF) throw new IOException("XMP 过大");
        byte[] out = new byte[length + 2];
        out[0] = (byte) 0xFF;
        out[1] = (byte) 0xE1;
        out[2] = (byte) (length >> 8);
        out[3] = (byte) length;
        System.arraycopy(XMP_IDENTIFIER, 0, out, 4, XMP_IDENTIFIER.length);
        System.arraycopy(packet, 0, out, 4 + XMP_IDENTIFIER.length, packet.length);
        return out;
    }

    private static long copy(ByteSource source, long offset, long length, OutputStream out)
            throws IOException {
        if (length <= 0) return 0;
        source.copyTo(offset, length, out);
        return length;
    }

    private static boolean startsWith(byte[] haystack, int at, byte[] needle) {
        if (at < 0 || at + needle.length > haystack.length) return false;
        for (int i = 0; i < needle.length; i++) {
            if (haystack[at + i] != needle[i]) return false;
        }
        return true;
    }

    private static long u32(byte[] data, int at) {
        return ((long) (data[at] & 0xFF) << 24)
                | ((long) (data[at + 1] & 0xFF) << 16)
                | ((long) (data[at + 2] & 0xFF) << 8)
                | (data[at + 3] & 0xFF);
    }

    private static long u64(byte[] data, int at) {
        long value = 0;
        for (int i = 0; i < 8; i++) value = (value << 8) | (data[at + i] & 0xFF);
        return value;
    }

    private static void putIntLe(byte[] data, int at, int value) {
        data[at] = (byte) value;
        data[at + 1] = (byte) (value >> 8);
        data[at + 2] = (byte) (value >> 16);
        data[at + 3] = (byte) (value >> 24);
    }
}
