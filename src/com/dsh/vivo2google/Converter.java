package com.dsh.vivo2google;

import android.content.ContentResolver;
import android.content.SharedPreferences;
import android.os.Bundle;

import java.io.IOException;

/** Runs one photo through the vivo → Google motion photo conversion. */
final class Converter {

    private Converter() {
    }

    /**
     * Converts [photo] and writes the result into `Pictures/<subdirectory>/`.
     *
     * Two input shapes are handled by the same writer. A paired photo contributes its JPEG
     * whole and its clip from a sibling file. An embedded one contributes the JPEG up to the
     * clip's start and the clip from inside the same file — the split vivo itself never
     * exposes, which is why this used to need a desktop script.
     */
    static void convert(ContentResolver resolver, MediaStoreHelper.Photo photo,
                        String subdirectory, boolean mvimgPrefix) throws IOException {
        String displayName = (mvimgPrefix ? "MVIMG_" : "") + photo.stem + ".jpg";
        ContentResolver contentResolver = resolver;
        if (photo.videoUri != null) {
            try (RandomSource still = RandomSource.open(contentResolver, photo.uri);
                 ByteSource clip = RandomSource.open(contentResolver, photo.videoUri)) {
                final long stillEnd = still.size();
                final long clipLength = MotionPhotoBuilder.clipLength(clip, 0, clip.size());
                if (clipLength <= 0) throw new IOException("视频段为空");
                photo.outputName = MediaStoreHelper.write(contentResolver, subdirectory,
                        displayName, output -> MotionPhotoBuilder.build(
                                still, stillEnd, clip, 0, clipLength, output));
            }
            return;
        }
        if (photo.embeddedOffset > 0) {
            try (RandomSource source = RandomSource.open(contentResolver, photo.uri)) {
                final long clipStart = photo.embeddedOffset;
                final long clipLength = MotionPhotoBuilder.clipLength(
                        source, clipStart, source.size() - clipStart);
                if (clipLength <= 0) throw new IOException("视频段为空");
                final long stillEnd = clipStart;
                photo.outputName = MediaStoreHelper.write(contentResolver, subdirectory,
                        displayName, output -> MotionPhotoBuilder.build(
                                source, stillEnd, source, clipStart, clipLength, output));
            }
            return;
        }
        throw new IOException("没有可用的视频");
    }

    /** Remembers the last output directory so the next launch starts where it left off. */
    static String restoreDirectory(SharedPreferences preferences) {
        return preferences.getString("output", "vivo2google");
    }

    static void saveDirectory(SharedPreferences preferences, String directory) {
        preferences.edit().putString("output", directory).apply();
    }
}
