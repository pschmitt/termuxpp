package dev.pschmitt.termux.api.apis;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import dev.pschmitt.termux.api.TermuxAPIConstants;
import dev.pschmitt.termux.shared.termux.clipboard.ClipboardImage;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Serves the image {@code tpp clipboard set --image} put on the Android clipboard.
 *
 * <p>The provider is not exported: other apps read the image only through the read grant the
 * clipboard gives the app that pastes it. It holds one image at a time, under a new name for every
 * set, so an app that still has the previous clip's URI gets "not found" instead of the new image.
 */
public class ClipboardImageProvider extends ContentProvider {

    static final String DIRECTORY = "clipboard-image";
    private static final String PATH = "image";
    private static final Pattern NAME = Pattern.compile("image-[0-9]+\\.[a-z]+");

    /** A stored clipboard image: its content URI and type. */
    public static final class Stored {
        public final Uri uri;
        public final String mimeType;

        Stored(Uri uri, String mimeType) {
            this.uri = uri;
            this.mimeType = mimeType;
        }
    }

    /**
     * Read an image from {@code in} (at most {@link ClipboardImage#MAX_BYTES}) and make it the
     * stored clipboard image. The type is {@code requestedType} when given, else what the leading
     * bytes show. The previous image stays in place when the new one is rejected.
     *
     * @throws IOException with a message for the user when the data is empty, too large, not a
     *                     known image format or not of the requested type
     */
    public static Stored store(Context context, InputStream in, @Nullable String requestedType) throws IOException {
        return store(new File(context.getFilesDir(), DIRECTORY), in, requestedType);
    }

    /** {@link #store(Context, InputStream, String)} into {@code dir}. */
    public static Stored store(File dir, InputStream in, @Nullable String requestedType) throws IOException {
        String requested = null;
        if (requestedType != null && !requestedType.isEmpty()) {
            requested = ClipboardImage.normalizeMimeType(requestedType);
            if (requested == null)
                throw new IOException("unsupported image type '" + requestedType + "' (use PNG, JPEG, WebP, GIF, BMP, HEIC, HEIF, AVIF, SVG or TIFF)");
        }
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("could not create " + dir);

        File partial = new File(dir, ".partial");
        byte[] head = new byte[ClipboardImage.SNIFF_BYTES];
        int headLength = 0;
        long total = 0;
        try (FileOutputStream out = new FileOutputStream(partial)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (headLength < head.length) {
                    int n = Math.min(read, head.length - headLength);
                    System.arraycopy(buffer, 0, head, headLength, n);
                    headLength += n;
                }
                total += read;
                if (total > ClipboardImage.MAX_BYTES) throw new IOException("the image is larger than 32 MiB");
                out.write(buffer, 0, read);
            }
            out.getFD().sync();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            partial.delete();
            throw e;
        }

        try {
            if (total == 0) throw new IOException("no image data on standard input");
            String sniffed = ClipboardImage.sniffMimeType(head, headLength);
            String type = requested != null ? requested : sniffed;
            if (type == null)
                throw new IOException("unrecognised image format: give its type with --type (PNG, JPEG, WebP, GIF and BMP are detected)");
            if (requested != null && sniffed != null && !sniffed.equals(requested))
                throw new IOException("the data is " + sniffed + ", not " + requested);

            File image = new File(dir, "image-" + System.currentTimeMillis() + "." + ClipboardImage.extensionFor(type));
            if (!partial.renameTo(image)) throw new IOException("could not store the image in " + dir);
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) {
                //noinspection ResultOfMethodCallIgnored
                if (!file.equals(image)) file.delete();
            }
            Uri uri = new Uri.Builder().scheme("content")
                .authority(TermuxAPIConstants.TERMUX_API_CLIPBOARD_URI_AUTHORITY)
                .appendPath(PATH).appendPath(image.getName()).build();
            return new Stored(uri, type);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            partial.delete();
        }
    }

    /** The stored file a URI names, or null when it names none. */
    @Nullable
    private File file(Uri uri) {
        Context context = getContext();
        if (context == null) return null;
        List<String> segments = uri.getPathSegments();
        if (segments.size() != 2 || !PATH.equals(segments.get(0)) || !NAME.matcher(segments.get(1)).matches()) return null;
        File file = new File(new File(context.getFilesDir(), DIRECTORY), segments.get(1));
        return file.isFile() ? file : null;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
        File file = file(uri);
        return file == null ? null : ClipboardImage.mimeTypeForName(file.getName());
    }

    @Nullable
    @Override
    public String[] getStreamTypes(@NonNull Uri uri, @NonNull String mimeTypeFilter) {
        String type = getType(uri);
        if (type == null) return null;
        if (mimeTypeFilter.equals("*/*") || mimeTypeFilter.equals("image/*") || mimeTypeFilter.equals(type))
            return new String[]{type};
        return null;
    }

    @Nullable
    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("The clipboard image is read-only");
        File file = file(uri);
        if (file == null) throw new FileNotFoundException("No such clipboard image: " + uri);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Nullable
    @Override
    public Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection,
                        @Nullable String[] selectionArgs, @Nullable String sortOrder) {
        File file = file(uri);
        if (file == null) return null;
        if (projection == null) projection = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(projection, 1);
        Object[] row = new Object[projection.length];
        for (int i = 0; i < projection.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(projection[i])) row[i] = file.getName();
            else if (OpenableColumns.SIZE.equals(projection[i])) row[i] = file.length();
        }
        cursor.addRow(row);
        return cursor;
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
        throw new UnsupportedOperationException("The clipboard image is read-only");
    }

    @Override
    public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
        throw new UnsupportedOperationException("The clipboard image is read-only");
    }

    @Override
    public int update(@NonNull Uri uri, @Nullable ContentValues values, @Nullable String selection,
                      @Nullable String[] selectionArgs) {
        throw new UnsupportedOperationException("The clipboard image is read-only");
    }
}
