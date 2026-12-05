package com.dsh.vivo2google;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * MediaStore reads and writes.
 *
 * Two paths in, because they behave differently: the system picker hands out URIs whose
 * grant covers only the picked item (its row may not report a folder), while album import
 * enumerates the images collection directly and knows where each photo lives. Both need the
 * same thing downstream — a still, and possibly the MP4 that sits beside it.
 */
final class MediaStoreHelper {

    private static final Uri IMAGES =
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
    private static final Uri VIDEOS =
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);

    /** One photo queued for conversion. */
    static final class Photo {
        final Uri uri;
        final String name;
        long size;
        String folder = "";
        String stem;
        String livePhotoId;
        long dateTaken;
        /** The real MediaStore image URI, when it can be recovered from a picker URI. */
        Uri mediaUri;

        /** Filled by detection: sibling MP4, or the offset of the video inside the JPEG. */
        String videoName;
        Uri videoUri;
        long videoSize;
        long embeddedOffset = -1;

        String status = "待检测";
        boolean ready;
        boolean done;
        String error;
        String outputName;

        Photo(Uri uri, String name, long size) {
            this.uri = uri;
            this.name = name;
            this.size = size;
            int dot = name.lastIndexOf('.');
            this.stem = dot > 0 ? name.substring(0, dot) : name;
        }

        boolean isJpeg() {
            String lower = name.toLowerCase(Locale.ROOT);
            return lower.endsWith(".jpg") || lower.endsWith(".jpeg");
        }
    }

    static final class Bucket {
        final String name;
        final String path;
        final int count;

        Bucket(String name, String path, int count) {
            this.name = name;
            this.path = path;
            this.count = count;
        }
    }

    private MediaStoreHelper() {
    }

    static List<Bucket> loadAlbums(ContentResolver resolver) {
        LinkedHashMap<String, Bucket> buckets = new LinkedHashMap<>();
        try (Cursor cursor = resolver.query(
                IMAGES,
                new String[]{
                        MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                        MediaStore.Images.Media.RELATIVE_PATH,
                },
                null, null,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME + " ASC")) {
            if (cursor == null) return new ArrayList<>();
            int nameIndex = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME);
            int pathIndex = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH);
            while (cursor.moveToNext()) {
                String name = nameIndex >= 0 ? cursor.getString(nameIndex) : null;
                String path = pathIndex >= 0 ? cursor.getString(pathIndex) : null;
                if (name == null) continue;
                Bucket existing = buckets.get(name);
                if (existing == null) {
                    buckets.put(name, new Bucket(name, path == null ? "" : path, 1));
                } else {
                    buckets.put(name, new Bucket(name, existing.path, existing.count + 1));
                }
            }
        } catch (RuntimeException ignored) {
            return new ArrayList<>();
        }
        List<Bucket> list = new ArrayList<>(buckets.values());
        list.sort((left, right) -> Integer.compare(right.count, left.count));
        return list;
    }

    static List<Photo> loadAlbum(ContentResolver resolver, Bucket bucket) {
        return queryImages(resolver,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME + " = ?",
                new String[]{bucket.name});
    }

    private static List<Photo> queryImages(ContentResolver resolver, String selection,
                                           String[] args) {
        List<Photo> photos = new ArrayList<>();
        String[] projection = {
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.DATE_TAKEN,
        };
        try (Cursor cursor = resolver.query(IMAGES, projection, selection, args,
                MediaStore.Images.Media._ID + " DESC")) {
            if (cursor == null) return photos;
            int idIndex = cursor.getColumnIndex(MediaStore.Images.Media._ID);
            int nameIndex = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME);
            int sizeIndex = cursor.getColumnIndex(MediaStore.Images.Media.SIZE);
            int pathIndex = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH);
            int dateIndex = cursor.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN);
            while (cursor.moveToNext()) {
                String name = nameIndex >= 0 ? cursor.getString(nameIndex) : null;
                if (name == null) continue;
                long id = idIndex >= 0 ? cursor.getLong(idIndex) : -1;
                long size = sizeIndex >= 0 ? cursor.getLong(sizeIndex) : 0;
                String path = pathIndex >= 0 ? cursor.getString(pathIndex) : "";
                Photo photo = new Photo(ContentUris.withAppendedId(IMAGES, id), name, size);
                photo.folder = path == null ? "" : path;
                photo.dateTaken = dateIndex >= 0 ? cursor.getLong(dateIndex) : 0;
                photo.mediaUri = ContentUris.withAppendedId(IMAGES, id);
                photos.add(photo);
            }
        } catch (RuntimeException ignored) {
        }
        return photos;
    }

    /**
     * Turns picked URIs into photos, recovering what the picker row withholds.
     *
     * The picker projection is not guaranteed to include `RELATIVE_PATH`, and the sibling
     * MP4 is found by folder, so a missing folder is recovered through a MediaStore lookup
     * by display name when the pick is granted full media access.
     */
    static List<Photo> loadPicked(ContentResolver resolver, List<Uri> uris) {
        List<Photo> photos = new ArrayList<>();
        for (Uri uri : uris) {
            String name = null;
            long size = 0;
            String folder = "";
            String[] projection = {
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.RELATIVE_PATH,
            };
            try (Cursor cursor = resolver.query(uri, projection, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
                    int sizeIndex = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE);
                    int pathIndex = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH);
                    name = nameIndex >= 0 ? cursor.getString(nameIndex) : null;
                    size = sizeIndex >= 0 ? cursor.getLong(sizeIndex) : 0;
                    folder = pathIndex >= 0 ? cursor.getString(pathIndex) : "";
                }
            } catch (RuntimeException ignored) {
            }
            if (name == null) continue;
            String[] real = recoverRealRow(resolver, uri, name, size);
            Photo photo = new Photo(
                    uri,
                    real != null ? real[0] : name,
                    size);
            photo.folder = real != null ? real[1] : folder;
            if (real != null && real.length > 3) {
                try {
                    photo.dateTaken = Long.parseLong(real[2]);
                } catch (NumberFormatException ignored) {
                }
                try {
                    photo.mediaUri = ContentUris.withAppendedId(
                            IMAGES, Long.parseLong(real[3]));
                } catch (NumberFormatException ignored) {
                }
            } else if ("media".equals(uri.getAuthority())
                    && uri.getPath() != null && uri.getPath().contains("/images/")) {
                photo.mediaUri = uri;
            }
            photos.add(photo);
        }
        return photos;
    }

    /**
     * Recovers the file name and folder a picker URI hides.
     *
     * Android 14+ photo picker rows — and vivo's build of it — report a synthetic display
     * name (`1000033372.jpg`) and no reliable folder. Both matter downstream: the name is
     * what the sibling MP4 is matched on, and the folder disambiguates same-named clips.
     * Two evidence sources are tried, most specific first: the picker id mapped back onto
     * the images collection, then a size fingerprint (a photo of a given byte size is
     * effectively unique within one camera roll).
     */
    private static String[] recoverRealRow(ContentResolver resolver, Uri uri,
                                           String pickerName, long size) {
        long id = -1;
        try {
            id = android.content.ContentUris.parseId(uri);
        } catch (RuntimeException ignored) {
        }
        if (id > 0) {
            // The picker often stores ids offset by 1_000_000_000 over the MediaStore id;
            // try the raw id first, then the plausible offsets.
            long[] guesses = {id, id - 1_000_000_000L, id % 1_000_000_000L};
            for (long guess : guesses) {
                if (guess <= 0) continue;
                String[] row = rowById(resolver, guess, pickerName);
                if (row != null) return row;
            }
        }
        if (size > 0) {
            String[] row = rowBySize(resolver, size, pickerName);
            if (row != null) return row;
        }
        return null;
    }

    private static String[] rowById(ContentResolver resolver, long id, String pickerName) {
        try (Cursor cursor = resolver.query(IMAGES,
                new String[]{
                        MediaStore.Images.Media.DISPLAY_NAME,
                        MediaStore.Images.Media.RELATIVE_PATH,
                        MediaStore.Images.Media.DATE_TAKEN,
                        MediaStore.Images.Media._ID,
                },
                MediaStore.Images.Media._ID + " = ?",
                new String[]{Long.toString(id)}, null)) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            String name = cursor.getString(0);
            if (name == null || name.equals(pickerName)) return null;
            String path = cursor.getString(1);
            return new String[]{name, path == null ? "" : path,
                    Long.toString(cursor.getLong(2)), Long.toString(cursor.getLong(3))};
        } catch (RuntimeException error) {
            return null;
        }
    }

    private static String[] rowBySize(ContentResolver resolver, long size, String pickerName) {
        try (Cursor cursor = resolver.query(IMAGES,
                new String[]{
                        MediaStore.Images.Media.DISPLAY_NAME,
                        MediaStore.Images.Media.RELATIVE_PATH,
                        MediaStore.Images.Media.DATE_TAKEN,
                        MediaStore.Images.Media._ID,
                },
                MediaStore.Images.Media.SIZE + " = ?",
                new String[]{Long.toString(size)},
                MediaStore.Images.Media._ID + " DESC")) {
            if (cursor == null) return null;
            while (cursor.moveToNext()) {
                String name = cursor.getString(0);
                if (name == null || name.equals(pickerName)) continue;
                String path = cursor.getString(1);
                return new String[]{name, path == null ? "" : path,
                        Long.toString(cursor.getLong(2)),
                        Long.toString(cursor.getLong(3))};
            }
            return null;
        } catch (RuntimeException error) {
            return null;
        }
    }

    /**
     * Finds the MP4 half of a vivo pair and fills in [photo].
     *
     * The pairing id vivo writes into both files is the only trustworthy link, so a
     * candidate whose id disagrees is rejected. A single same-stem candidate without a
     * readable id is still accepted — that is the edited-copy case the desktop tool also
     * falls back to — and the folder check keeps a same-named clip from another roll out.
     */
    static void detect(ContentResolver resolver, Photo photo) {
        photo.livePhotoId = null;
        photo.embeddedOffset = -1;

        ByteSource still = null;
        try {
            still = RandomSource.open(resolver, photo.uri);
            if (photo.size <= 0) photo.size = still.size();
            photo.livePhotoId = MotionPhotoBuilder.livePhotoId(still);

            Candidate chosen = chooseCandidate(resolver, photo,
                    queryVideos(resolver, photo.stem));
            if (chosen == null) {
                // The pairing camera names both halves the same, but a renamed or edited
                // copy breaks that link. vivo still writes the two files in the same
                // second and stamps the same id into both, so a capture-time window is a
                // fallback that does not depend on the file name at all.
                chosen = chooseCandidate(resolver, photo,
                        queryVideosNear(resolver, photo.dateTaken));
            }
            if (chosen != null) {
                photo.videoName = chosen.name;
                photo.videoUri = chosen.uri;
                photo.videoSize = chosen.size;
                photo.status = "配对视频 " + chosen.name;
                photo.ready = true;
                Logger.log("检测 " + photo.name + " → 配对视频 " + chosen.name
                        + " (" + (chosen.size / 1024) + "KB)");
                return;
            }

            long embedded = MotionPhotoBuilder.embeddedVideoOffset(still, still.size());
            if (embedded > 0) {
                photo.embeddedOffset = embedded;
                photo.status = "内含视频 " + ((still.size() - embedded) / 1024 / 1024) + " MB";
                photo.ready = true;
                Logger.log("检测 " + photo.name + " → 内含视频 "
                        + ((still.size() - embedded) / 1024) + "KB");
                return;
            }
            photo.status = "未找到配对视频（不是 vivo 实况照片？）";
            photo.ready = false;
            Logger.log("检测 " + photo.name + " → 未找到配对视频"
                    + "（id=" + photo.livePhotoId + "，date=" + photo.dateTaken
                    + "，folder=" + photo.folder + "）");
        } catch (SecurityException denied) {
            photo.status = "缺少视频读取权限：请在系统设置里允许访问所有照片和视频";
            photo.ready = false;
            Logger.log("检测 " + photo.name + " → 视频权限缺失");
        } catch (IOException | RuntimeException error) {
            photo.error = error.getMessage();
            photo.status = "读取失败：" + (error.getMessage() == null ? "未知错误" : error.getMessage());
            photo.ready = false;
            Logger.log("检测 " + photo.name + " → 读取失败：" + photo.error);
        } finally {
            if (still != null) still.close();
        }
    }

    private static final class Candidate {
        final Uri uri;
        final String name;
        long size;
        final String folder;
        String id;

        Candidate(Uri uri, String name, long size, String folder) {
            this.uri = uri;
            this.name = name;
            this.size = size;
            this.folder = folder;
        }
    }

    private static List<Candidate> queryVideos(ContentResolver resolver, String stem) {
        List<Candidate> candidates = new ArrayList<>();
        String[] projection = {
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.RELATIVE_PATH,
        };
        String selection = MediaStore.Video.Media.DISPLAY_NAME + " LIKE ?";
        try (Cursor cursor = resolver.query(VIDEOS, projection, selection,
                new String[]{stem + ".%"}, null)) {
            if (cursor == null) return candidates;
            int idIndex = cursor.getColumnIndex(MediaStore.Video.Media._ID);
            int nameIndex = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME);
            int sizeIndex = cursor.getColumnIndex(MediaStore.Video.Media.SIZE);
            int pathIndex = cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH);
            while (cursor.moveToNext()) {
                String name = nameIndex >= 0 ? cursor.getString(nameIndex) : null;
                if (name == null) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".mp4") && !lower.endsWith(".mov")
                        && !lower.endsWith(".m4v")) {
                    continue;
                }
                int dot = name.lastIndexOf('.');
                String candidateStem = dot > 0 ? name.substring(0, dot) : name;
                if (!candidateStem.equals(stem)) continue;
                long id = idIndex >= 0 ? cursor.getLong(idIndex) : -1;
                long size = sizeIndex >= 0 ? cursor.getLong(sizeIndex) : 0;
                String path = pathIndex >= 0 ? cursor.getString(pathIndex) : "";
                candidates.add(new Candidate(
                        ContentUris.withAppendedId(VIDEOS, id), name, size,
                        path == null ? "" : path));
            }
        }
        return candidates;
    }

    /**
     * Videos captured within a few seconds of the still — vivo's pairing without the name.
     *
     * The pair is written in one shot, so the two capture times are equal to the second;
     * the window is generous enough for clock rounding and tight enough that a burst of
     * close-together takes does not all match.
     */
    private static List<Candidate> queryVideosNear(ContentResolver resolver, long dateTaken) {
        List<Candidate> candidates = new ArrayList<>();
        if (dateTaken <= 0) return candidates;
        String[] projection = {
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.RELATIVE_PATH,
                MediaStore.Video.Media._ID,
        };
        String selection = MediaStore.Video.Media.DATE_TAKEN + " BETWEEN ? AND ?";
        String[] args = {Long.toString(dateTaken - 5000), Long.toString(dateTaken + 5000)};
        try (Cursor cursor = resolver.query(VIDEOS, projection, selection, args,
                MediaStore.Video.Media._ID + " DESC")) {
            if (cursor == null) return candidates;
            while (cursor.moveToNext()) {
                String name = cursor.getString(0);
                if (name == null) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".mp4") && !lower.endsWith(".mov")
                        && !lower.endsWith(".m4v")) {
                    continue;
                }
                String path = cursor.getString(2);
                candidates.add(new Candidate(
                        ContentUris.withAppendedId(VIDEOS, cursor.getLong(3)),
                        name, cursor.getLong(1), path == null ? "" : path));
            }
        }
        return candidates;
    }

    private static Candidate chooseCandidate(ContentResolver resolver, Photo photo,
                                             List<Candidate> candidates) {
        if (candidates.isEmpty()) return null;
        List<Candidate> sameFolder = new ArrayList<>();
        if (!photo.folder.isEmpty()) {
            for (Candidate candidate : candidates) {
                if (normalize(candidate.folder).equals(normalize(photo.folder))) {
                    sameFolder.add(candidate);
                }
            }
        }
        List<Candidate> pool = sameFolder.isEmpty() ? candidates : sameFolder;
        if (pool.size() > 1 && photo.livePhotoId != null) {
            for (Candidate candidate : pool) {
                String id = candidateId(resolver, candidate);
                candidate.id = id;
                if (photo.livePhotoId.equals(id)) return candidate;
            }
            // Every id disagrees: pairing the wrong clip is worse than converting nothing.
            boolean anyId = false;
            for (Candidate candidate : pool) anyId |= candidate.id != null;
            if (anyId) return null;
        }
        if (pool.size() > 1) {
            Candidate best = pool.get(0);
            for (Candidate candidate : pool) {
                if (candidate.size > best.size) best = candidate;
            }
            return best;
        }
        return pool.get(0);
    }

    private static String candidateId(ContentResolver resolver, Candidate candidate) {
        try (RandomSource source = RandomSource.open(resolver, candidate.uri)) {
            return MotionPhotoBuilder.livePhotoId(source);
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    private static String normalize(String path) {
        String trimmed = path == null ? "" : path.trim();
        while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        return trimmed;
    }

    /** Writes one converted file into `Pictures/<subdirectory>/`. */
    static String write(ContentResolver resolver, String subdirectory, String displayName,
                        Writer writer) throws IOException {
        String folder = subdirectory.trim();
        while (folder.startsWith("/")) folder = folder.substring(1);
        while (folder.endsWith("/")) folder = folder.substring(0, folder.length() - 1);
        String relativePath =
                folder.isEmpty() ? "Pictures/" : "Pictures/" + folder + "/";
        String unique = uniqueName(resolver, relativePath, displayName);
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, unique);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri target = resolver.insert(IMAGES, values);
        if (target == null) throw new IOException("无法在 " + relativePath + " 创建文件");
        boolean ok = false;
        try (OutputStream output = resolver.openOutputStream(target)) {
            if (output == null) throw new IOException("无法写入文件");
            writer.write(output);
            ok = true;
        } finally {
            if (ok) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(target, done, null, null);
            } else {
                resolver.delete(target, null, null);
            }
        }
        return unique;
    }

    interface Writer {
        void write(OutputStream output) throws IOException;
    }

    private static String uniqueName(ContentResolver resolver, String relativePath,
                                     String displayName) {
        int dot = displayName.lastIndexOf('.');
        String base = dot > 0 ? displayName.substring(0, dot) : displayName;
        String extension = dot > 0 ? displayName.substring(dot) : "";
        String candidate = displayName;
        int counter = 1;
        while (exists(resolver, relativePath, candidate)) {
            candidate = base + "_" + counter + extension;
            counter++;
        }
        return candidate;
    }

    private static boolean exists(ContentResolver resolver, String relativePath, String name) {
        try (Cursor cursor = resolver.query(IMAGES,
                new String[]{MediaStore.Images.Media._ID},
                MediaStore.Images.Media.RELATIVE_PATH + " = ? AND "
                        + MediaStore.Images.Media.DISPLAY_NAME + " = ?",
                new String[]{relativePath, name}, null)) {
            return cursor != null && cursor.getCount() > 0;
        } catch (RuntimeException error) {
            return false;
        }
    }
}
