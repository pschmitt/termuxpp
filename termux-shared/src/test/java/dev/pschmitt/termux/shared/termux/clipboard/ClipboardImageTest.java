package dev.pschmitt.termux.shared.termux.clipboard;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class ClipboardImageTest {

    private static String sniff(int... bytes) {
        byte[] head = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) head[i] = (byte) bytes[i];
        return ClipboardImage.sniffMimeType(head, head.length);
    }

    @Test public void theCommonImageFormatsAreRecognisedByTheirMagicBytes() {
        assertEquals("image/png", sniff(0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13));
        assertEquals("image/jpeg", sniff(0xFF, 0xD8, 0xFF, 0xE0));
        assertEquals("image/gif", sniff('G', 'I', 'F', '8', '9', 'a'));
        assertEquals("image/webp", sniff('R', 'I', 'F', 'F', 1, 2, 3, 4, 'W', 'E', 'B', 'P'));
        assertEquals("image/bmp", sniff('B', 'M', 1, 2, 3, 4));
    }

    @Test public void otherDataAndShortHeadsAreNotImages() {
        byte[] text = "hello world!".getBytes(StandardCharsets.US_ASCII);
        assertNull(ClipboardImage.sniffMimeType(text, text.length));
        assertNull(sniff(0x89, 'P', 'N', 'G'));
        assertNull(sniff('R', 'I', 'F', 'F', 1, 2, 3, 4, 'W', 'A', 'V', 'E'));
        assertNull(sniff());
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        assertNull("only the first LENGTH bytes count", ClipboardImage.sniffMimeType(png, 4));
    }

    @Test public void requestedTypesAreNormalisedOrRejected() {
        assertEquals("image/jpeg", ClipboardImage.normalizeMimeType("image/jpg"));
        assertEquals("image/png", ClipboardImage.normalizeMimeType(" Image/PNG; charset=binary "));
        assertEquals("image/svg+xml", ClipboardImage.normalizeMimeType("image/svg+xml"));
        assertNull(ClipboardImage.normalizeMimeType("text/plain"));
        assertNull(ClipboardImage.normalizeMimeType("image/x-unknown"));
        assertNull(ClipboardImage.normalizeMimeType("image/"));
        assertNull(ClipboardImage.normalizeMimeType(null));
    }

    @Test public void storedNamesMapBackToTheirType() {
        assertEquals("jpg", ClipboardImage.extensionFor("image/jpeg"));
        assertEquals("image/jpeg", ClipboardImage.mimeTypeForName("image-1.jpg"));
        assertEquals("image/webp", ClipboardImage.mimeTypeForName("image-1.webp"));
        assertNull(ClipboardImage.mimeTypeForName("image-1"));
        assertNull(ClipboardImage.mimeTypeForName("image-1.txt"));
        assertNull(ClipboardImage.extensionFor("text/plain"));
    }
}
