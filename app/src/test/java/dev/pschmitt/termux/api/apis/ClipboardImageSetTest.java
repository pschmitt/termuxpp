package dev.pschmitt.termux.api.apis;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import dev.pschmitt.termux.api.TermuxAPIConstants;
import dev.pschmitt.termux.shared.termux.clipboard.ClipboardImage;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class ClipboardImageSetTest {
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R', 0, 1, 2, 3};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F'};

    private Context context;
    private ClipboardManager clipboard;
    private ContentResolver resolver;

    @Before public void setUp() {
        context = RuntimeEnvironment.getApplication();
        clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        resolver = context.getContentResolver();
        Robolectric.setupContentProvider(ClipboardImageProvider.class, TermuxAPIConstants.TERMUX_API_CLIPBOARD_URI_AUTHORITY);
    }

    private String set(byte[] data, String type) {
        return ClipboardAPI.setImage(context, clipboard, new ByteArrayInputStream(data), type);
    }

    private byte[] read(Uri uri) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ClipboardImage.copy(resolver, uri, out);
        return out.toByteArray();
    }

    @Test public void anImageOnStandardInputBecomesTheClipboardImage() throws IOException {
        assertEquals("ok\n", set(PNG, null));
        ClipData clip = clipboard.getPrimaryClip();
        assertNotNull(clip);
        assertEquals("image/png", clip.getDescription().getMimeType(0));
        ClipboardImage image = ClipboardImage.find(clip, resolver);
        assertNotNull("tpp clipboard get finds what set stored", image);
        assertEquals("image/png", image.mimeType);
        assertArrayEquals("the bytes are untouched", PNG, read(image.uri));
        assertEquals(TermuxAPIConstants.TERMUX_API_CLIPBOARD_URI_AUTHORITY, image.uri.getAuthority());

        try (Cursor cursor = resolver.query(image.uri, null, null, null, null)) {
            assertNotNull(cursor);
            assertTrue(cursor.moveToFirst());
            assertEquals(PNG.length, cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)));
        }
    }

    @Test public void aNewImageReplacesThePreviousOneAndItsUri() throws IOException {
        assertEquals("ok\n", set(PNG, null));
        Uri first = clipboard.getPrimaryClip().getItemAt(0).getUri();
        assertEquals("ok\n", set(JPEG, "image/jpg"));
        Uri second = clipboard.getPrimaryClip().getItemAt(0).getUri();
        assertNotEquals(first, second);
        assertEquals("image/jpeg", resolver.getType(second));
        assertArrayEquals(JPEG, read(second));
        assertNull("the previous image is gone", resolver.getType(first));
        File dir = new File(context.getFilesDir(), ClipboardImageProvider.DIRECTORY);
        assertEquals(Arrays.toString(dir.list()), 1, dir.list().length);
    }

    @Test public void anExplicitTypeCoversFormatsThatAreNotDetected() throws IOException {
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes();
        assertTrue(set(svg, null).startsWith("error\nunrecognised image format"));
        assertEquals("ok\n", set(svg, "image/svg+xml"));
        assertArrayEquals(svg, read(clipboard.getPrimaryClip().getItemAt(0).getUri()));
    }

    @Test public void rejectedDataLeavesTheClipboardAlone() throws IOException {
        assertEquals("ok\n", set(PNG, null));
        Uri kept = clipboard.getPrimaryClip().getItemAt(0).getUri();
        assertEquals("error\nno image data on standard input\n", set(new byte[0], null));
        assertEquals("error\nthe data is image/png, not image/jpeg\n", set(PNG, "image/jpeg"));
        assertTrue(set(PNG, "text/plain").startsWith("error\nunsupported image type 'text/plain'"));
        assertEquals(kept, clipboard.getPrimaryClip().getItemAt(0).getUri());
        assertArrayEquals(PNG, read(kept));
    }

    @Test public void imagesOver32MiBAreRefused() {
        InputStream huge = new InputStream() {
            long left = ClipboardImage.MAX_BYTES + 1;
            @Override public int read() {
                return left-- > 0 ? 0 : -1;
            }
            @Override public int read(byte[] b, int off, int len) {
                if (left <= 0) return -1;
                int n = (int) Math.min(len, left);
                Arrays.fill(b, off, off + n, (byte) 0);
                left -= n;
                return n;
            }
        };
        assertEquals("error\nthe image is larger than 32 MiB\n",
            ClipboardAPI.setImage(context, clipboard, huge, "image/png"));
        File dir = new File(context.getFilesDir(), ClipboardImageProvider.DIRECTORY);
        assertFalse(new File(dir, ".partial").exists());
    }

    @Test public void onlyStoredNamesAreServed() {
        Uri outside = Uri.parse("content://" + TermuxAPIConstants.TERMUX_API_CLIPBOARD_URI_AUTHORITY + "/image/..%2Fsecret");
        assertNull(resolver.getType(outside));
        assertThrows(java.io.FileNotFoundException.class, () -> resolver.openInputStream(outside));
    }
}
