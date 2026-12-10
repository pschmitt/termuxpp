package dev.pschmitt.termux.shared.termux.clipboard;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ContentResolver;
import android.net.Uri;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/** A clipboard image backed by an Android content provider. */
public final class ClipboardImage {
    public static final long MAX_BYTES = 32L * 1024 * 1024;

    public final Uri uri;
    public final String mimeType;

    private ClipboardImage(Uri uri, String mimeType) {
        this.uri = uri;
        this.mimeType = mimeType;
    }

    @Nullable
    public static ClipboardImage find(@Nullable ClipData clip, ContentResolver resolver) {
        if (clip == null || clip.getItemCount() == 0) return null;
        Uri uri = clip.getItemAt(0).getUri();
        if (uri == null) return null;

        String type = resolver.getType(uri);
        ClipDescription description = clip.getDescription();
        for (int i = 0; type == null && description != null && i < description.getMimeTypeCount(); i++) {
            String candidate = description.getMimeType(i);
            if (candidate.startsWith("image/")) type = candidate;
        }
        if (type == null || !type.startsWith("image/")) return null;
        return new ClipboardImage(uri, type);
    }

    /** The image types an image set accepts, with the file extension they are stored under. */
    private static final String[][] TYPES = {
        {"image/png", "png"},
        {"image/jpeg", "jpg"},
        {"image/webp", "webp"},
        {"image/gif", "gif"},
        {"image/bmp", "bmp"},
        {"image/heic", "heic"},
        {"image/heif", "heif"},
        {"image/avif", "avif"},
        {"image/svg+xml", "svg"},
        {"image/tiff", "tiff"},
    };

    /** The number of leading bytes {@link #sniffMimeType} looks at. */
    public static final int SNIFF_BYTES = 12;

    /**
     * The image type of data starting with {@code head} (PNG, JPEG, WebP, GIF or BMP), or null when
     * the bytes are none of them.
     */
    @Nullable
    public static String sniffMimeType(byte[] head, int length) {
        if (startsWith(head, length, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) return "image/png";
        if (startsWith(head, length, 0, 0xFF, 0xD8, 0xFF)) return "image/jpeg";
        if (startsWith(head, length, 0, 'G', 'I', 'F', '8')) return "image/gif";
        if (startsWith(head, length, 0, 'R', 'I', 'F', 'F') && startsWith(head, length, 8, 'W', 'E', 'B', 'P'))
            return "image/webp";
        if (startsWith(head, length, 0, 'B', 'M') && length >= 6) return "image/bmp";
        return null;
    }

    /**
     * The canonical form of an image type a caller asked for ({@code image/jpg} is
     * {@code image/jpeg}, parameters and case are dropped), or null when it is not one of the
     * types an image set accepts.
     */
    @Nullable
    public static String normalizeMimeType(@Nullable String type) {
        if (type == null) return null;
        String value = type.trim().toLowerCase(Locale.ROOT);
        int parameters = value.indexOf(';');
        if (parameters >= 0) value = value.substring(0, parameters).trim();
        if (value.equals("image/jpg") || value.equals("image/pjpeg")) value = "image/jpeg";
        if (value.equals("image/x-ms-bmp")) value = "image/bmp";
        return extensionFor(value) == null ? null : value;
    }

    /** The file extension an image of {@code mimeType} is stored under, or null for other types. */
    @Nullable
    public static String extensionFor(@Nullable String mimeType) {
        for (String[] type : TYPES) if (type[0].equals(mimeType)) return type[1];
        return null;
    }

    /** The image type of a stored file name, from its extension, or null. */
    @Nullable
    public static String mimeTypeForName(@Nullable String name) {
        if (name == null) return null;
        int dot = name.lastIndexOf('.');
        if (dot < 0) return null;
        String extension = name.substring(dot + 1);
        for (String[] type : TYPES) if (type[1].equals(extension)) return type[0];
        return null;
    }

    private static boolean startsWith(byte[] data, int length, int offset, int... prefix) {
        if (length < offset + prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if ((data[offset + i] & 0xFF) != prefix[i]) return false;
        return true;
    }

    public static void copy(ContentResolver resolver, Uri uri, OutputStream out) throws IOException {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException("Could not open clipboard image");
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_BYTES) throw new IOException("The image is larger than 32 MiB");
                out.write(buffer, 0, read);
            }
        }
    }
}
