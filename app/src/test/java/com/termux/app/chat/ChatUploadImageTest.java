package com.termux.app.chat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;

import java.io.ByteArrayOutputStream;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatUploadImageTest {

    private static byte[] encode(int w, int h, Bitmap.CompressFormat format) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.eraseColor(Color.rgb(40, 120, 200));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(format, 95, out);
        return out.toByteArray();
    }

    private static int[] size(byte[] bytes) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        return new int[] {o.outWidth, o.outHeight};
    }

    @Test
    public void aLargePhotoIsShrunkToAJpegOfAtMostTheMaximumSide() {
        byte[] photo = encode(6128, 3000, Bitmap.CompressFormat.PNG);
        ChatUploadImage up = ChatUploadImage.forUpload(photo, "image/png", "PXL_1.png");
        assertEquals("image/jpeg", up.mimeType);
        assertEquals("PXL_1.jpg", up.filename);
        int[] s = size(up.bytes);
        assertTrue(s[0] + "x" + s[1], Math.max(s[0], s[1]) <= ChatUploadImage.MAX_SIDE);
        assertTrue(Math.max(s[0], s[1]) > ChatUploadImage.MAX_SIDE / 2);
    }

    @Test
    public void aSmallScreenshotPassesUnchanged() {
        byte[] shot = encode(1080, 2000, Bitmap.CompressFormat.PNG);
        ChatUploadImage up = ChatUploadImage.forUpload(shot, "image/png", "shot.png");
        assertArrayEquals(shot, up.bytes);
        assertEquals("image/png", up.mimeType);
        assertEquals("shot.png", up.filename);
    }

    @Test
    public void otherFilesPassUnchanged() {
        byte[] pdf = "%PDF-1.7 not an image".getBytes();
        ChatUploadImage up = ChatUploadImage.forUpload(pdf, "application/pdf", "a.pdf");
        assertArrayEquals(pdf, up.bytes);
        assertEquals("application/pdf", up.mimeType);
    }

    @Test
    public void jpegNames() {
        assertEquals("a.jpg", ChatUploadImage.jpegName("a.heic"));
        assertEquals("image.jpg", ChatUploadImage.jpegName(""));
        assertEquals("noext.jpg", ChatUploadImage.jpegName("noext"));
    }
}
