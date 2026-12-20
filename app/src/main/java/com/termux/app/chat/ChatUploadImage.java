package com.termux.app.chat;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

/**
 * Shrinks a photo before it is uploaded to the host. An agent needs no 50-megapixel picture (Claude scales images
 * to about 1568 px anyway), a 13 MB upload took long and ran into the daemon's body limit, and a camera photo carries
 * EXIF data, GPS position included, that has no business on the host. Small images (screenshots) pass unchanged, so
 * their text stays as sharp as it was.
 */
final class ChatUploadImage {
    /** The longest side of an uploaded photo. */
    static final int MAX_SIDE = 2048;
    /** Images up to this size and {@link #MAX_SIDE} pass unchanged. */
    static final int KEEP_BYTES = 1_500_000;
    private static final int JPEG_QUALITY = 85;

    final byte[] bytes;
    final String mimeType;
    final String filename;

    private ChatUploadImage(byte[] bytes, String mimeType, String filename) {
        this.bytes = bytes;
        this.mimeType = mimeType;
        this.filename = filename;
    }

    /** The image to upload for {@code bytes}: shrunk to a JPEG when it is large, else the bytes as they are. */
    @NonNull
    static ChatUploadImage forUpload(@NonNull byte[] bytes, @NonNull String mimeType, @NonNull String filename) {
        return forUpload(bytes, mimeType, filename, true);
    }

    /**
     * {@code stripLocation} false (setting {@code sessions.chat.uploads.strip-location}): a photo small enough passes
     * unchanged, and a shrunk one keeps the original's EXIF data, location included.
     */
    @NonNull
    static ChatUploadImage forUpload(@NonNull byte[] bytes, @NonNull String mimeType, @NonNull String filename,
                                     boolean stripLocation) {
        ChatUploadImage same = new ChatUploadImage(bytes, mimeType, filename);
        if (!mimeType.startsWith("image/") || mimeType.equals("image/gif") || mimeType.equals("image/svg+xml")) return same;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        int w = bounds.outWidth, h = bounds.outHeight;
        if (w <= 0 || h <= 0) return same;
        boolean jpeg = mimeType.equals("image/jpeg") || mimeType.equals("image/jpg");
        // A camera JPEG always goes through here, so its EXIF (GPS) never leaves the phone
        if (!jpeg && bytes.length <= KEEP_BYTES && Math.max(w, h) <= MAX_SIDE) return same;
        if (jpeg && bytes.length <= KEEP_BYTES && Math.max(w, h) <= MAX_SIDE && (!stripLocation || !hasExif(bytes))) {
            return same;
        }
        int sample = 1;
        while (Math.max(w, h) / (sample * 2) >= MAX_SIDE) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        if (decoded == null) return same;
        Bitmap shown = scaleAndRotate(decoded, orientation(bytes));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!shown.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return same;
        if (shown != decoded) shown.recycle();
        decoded.recycle();
        byte[] result = out.toByteArray();
        if (!stripLocation && jpeg) result = withExifOf(bytes, result);
        return new ChatUploadImage(result, "image/jpeg", jpegName(filename));
    }

    @NonNull
    private static Bitmap scaleAndRotate(@NonNull Bitmap b, int orientation) {
        Matrix m = new Matrix();
        float scale = Math.min(1f, (float) MAX_SIDE / Math.max(b.getWidth(), b.getHeight()));
        if (scale < 1f) m.postScale(scale, scale);
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90: m.postRotate(90); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270); break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.postScale(1, -1); break;
            default: break;
        }
        if (m.isIdentity()) return b;
        return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
    }

    /** The EXIF tags worth keeping copied from {@code original} into the shrunk JPEG, upright already. */
    private static final String[] KEPT_TAGS = {
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
    };

    @NonNull
    private static byte[] withExifOf(@NonNull byte[] original, @NonNull byte[] shrunk) {
        java.io.File tmp = null;
        try {
            ExifInterface from = new ExifInterface(new ByteArrayInputStream(original));
            tmp = java.io.File.createTempFile("chat-upload", ".jpg");
            java.nio.file.Files.write(tmp.toPath(), shrunk);
            ExifInterface to = new ExifInterface(tmp.getAbsolutePath());
            for (String tag : KEPT_TAGS) {
                String v = from.getAttribute(tag);
                if (v != null) to.setAttribute(tag, v);
            }
            to.saveAttributes();
            return java.nio.file.Files.readAllBytes(tmp.toPath());
        } catch (Exception e) {
            return shrunk;
        } finally {
            if (tmp != null) //noinspection ResultOfMethodCallIgnored
                tmp.delete();
        }
    }

    private static int orientation(@NonNull byte[] bytes) {
        try {
            return new ExifInterface(new ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (Exception e) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    private static boolean hasExif(@NonNull byte[] bytes) {
        try {
            ExifInterface exif = new ExifInterface(new ByteArrayInputStream(bytes));
            return exif.getLatLong(new float[2]) || exif.getAttribute(ExifInterface.TAG_MAKE) != null
                || exif.getAttribute(ExifInterface.TAG_DATETIME) != null;
        } catch (Exception e) {
            return false;
        }
    }

    @NonNull
    static String jpegName(@Nullable String filename) {
        if (filename == null || filename.isEmpty()) return "image.jpg";
        int dot = filename.lastIndexOf('.');
        String stem = dot > 0 ? filename.substring(0, dot) : filename;
        return stem + ".jpg";
    }
}
