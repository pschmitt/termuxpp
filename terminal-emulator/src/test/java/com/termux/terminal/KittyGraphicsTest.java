package com.termux.terminal;

import static org.junit.Assert.assertArrayEquals;

import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

/**
 * Tests for the kitty graphics protocol `APC _G` commands.
 *
 * - https://sw.kovidgoyal.net/kitty/graphics-protocol/
 *
 * Note that the android `Bitmap` and `BitmapFactory` classes are not available in unit tests since
 * `unitTests.returnDefaultValues` is enabled for the `terminal-emulator` module, which makes
 * `Bitmap.createBitmap()` return `null`, so no image can ever actually be placed on the screen here.
 * Commands that display an image therefore always respond with an `EBADPNG` error in these tests,
 * while the same commands respond with `OK` on a device. Everything up to creating the bitmap does
 * not depend on the android platform and is covered, and the code that operates on placements after
 * they have been created is covered by creating the placements directly instead, check
 * {@link #testDeleteKittyImagePlacementsClearsTheCellsOfThePlacements()}.
 */
public class KittyGraphicsTest extends TerminalTestCase {

    /** A valid `1x1` `PNG` image, `base64` encoded, which decodes to 70 bytes. */
    private static final String PNG_BASE64 =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFAAH/q842iQAAAABJRU5ErkJggg==";

    /** The length of the image data {@link #PNG_BASE64} decodes to. */
    private static final int PNG_LENGTH = 70;

    /** The first chunk of {@link #PNG_BASE64}, whose length is a multiple of `4` as required. */
    private static final String PNG_BASE64_CHUNK_0 = PNG_BASE64.substring(0, 40);
    private static final String PNG_BASE64_CHUNK_1 = PNG_BASE64.substring(40);

    /** Raw `RGB` (`f=24`) pixel data for a `1x1` and a `2x2` image, `base64` encoded. */
    private static final String RGB_BASE64_1X1 = "AQID";
    private static final String RGB_BASE64_2X2 = "AQIDBAUGBwgJCgsM";

    /** Raw `RGBA` (`f=32`) pixel data for a `1x1` and a `2x2` image, `base64` encoded. */
    private static final String RGBA_BASE64_1X1 = "AQIDBA==";
    private static final String RGBA_BASE64_2X2 = "AQIDBAUGBwgJCgsMDQ4PEA==";



    /** The start of a `PNG` that says it has the dimensions, which is all that is read of it here. */
    private static String pngOf(int width, int height) {
        byte[] png = Arrays.copyOf(Base64.getDecoder().decode(PNG_BASE64), PNG_LENGTH);
        java.nio.ByteBuffer.wrap(png).putInt(16, width).putInt(20, height);
        return Base64.getEncoder().encodeToString(png);
    }

    public void testImageTooLargeToBeDrawnIsRefused() {
        withTerminalSized(10, 5);
        int side = (int) Math.sqrt(TerminalBitmap.MAX_BITMAP_SIZE / 4.0);
        assertTrue(TerminalBitmap.canDraw(side, side));
        assertFalse(TerminalBitmap.canDraw(side + 1, side + 1));
        assertFalse(TerminalBitmap.canDraw(Integer.MAX_VALUE, Integer.MAX_VALUE));

        assertEnteringStringGivesResponse("\033_Ga=t,f=100,i=7;" + pngOf(side, side) + "\033\\",
            "\033_Gi=7;OK\033\\");
        // Its data is tiny, whatever it unpacks to
        assertEnteringStringGivesResponse("\033_Ga=t,f=100,i=8;" + pngOf(20000, 10000) + "\033\\",
            "\033_Gi=8;ENOSPC:image of 20000x10000 pixels is too large to be drawn\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,U=1,i=8,c=2,r=2\033\\",
            "\033_Gi=8;ENOENT:no image transmitted for image id\033\\");
    }



    /* Capability queries (`a=q`). */

    public void testCapabilityQueryRespondsOk() {
        // The exact string yazi and the kitty documentation use for probing terminal support.
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse(
            "\033_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA\033\\",
            "\033_Gi=31;OK\033\\");
    }

    public void testCapabilityQueryDoesNotPaintScreen() {
        withTerminalSized(2, 2);
        assertEnteringStringGivesResponse(
            "\033_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA\033\\",
            "\033_Gi=31;OK\033\\");
        assertLinesAre("  ", "  ");
    }

    public void testCapabilityQueryWithoutImageIdIsSilent() {
        // A response cannot be matched with the command that caused it without an image id.
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse("\033_Ga=q,t=d,f=24;AAAA\033\\", "");
    }

    public void testCapabilityQueryWithUnsupportedTransmissionMediumRespondsError() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse(
            "\033_Gi=31,s=1,v=1,a=q,t=f,f=24;L3RtcC9pbWc=\033\\",
            "\033_Gi=31;ENOENT:image file not found: /tmp/img\033\\");
    }

    public void testCapabilityQueryValidatesTheImageData() {
        // A capability query must not blindly respond with `OK`, since a client uses the response to
        // decide what it can send.
        withTerminalSized(10, 5);

        // The pixel dimensions of the raw formats must match the length of the image data.
        assertEnteringStringGivesResponse(
            "\033_Gi=31,s=2,v=2,a=q,t=d,f=24;AAAA\033\\",
            "\033_Gi=31;EINVAL:image data of length 3 does not match the 12 bytes required for pixel dimensions 2x2\033\\");

        assertEnteringStringGivesResponse(
            "\033_Gi=31,a=q,t=d,f=32;" + RGBA_BASE64_1X1 + "\033\\",
            "\033_Gi=31;EINVAL:missing pixel dimensions for image data of length 4\033\\");

        // Zlib compressed image data (`o=z`) with invalid zlib stream returns `EBADDATA`.
        assertEnteringStringGivesResponse(
            "\033_Gi=31,s=1,v=1,a=q,t=d,f=24,o=z;AAAA\033\\",
            "\033_Gi=31;EBADDATA:invalid zlib image data: unknown compression method\033\\");

        // The image data must be valid `base64`.
        assertEnteringStringGivesResponse(
            "\033_Gi=31,s=1,v=1,a=q,t=d,f=24;AA!A\033\\",
            "\033_Gi=31;EBADDATA:invalid base64 image data\033\\");
    }

    public void testCapabilityQueryDoesNotStoreTheImage() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse(
            "\033_Gi=31,s=1,v=1,a=q,t=d,f=24;" + RGB_BASE64_1X1 + "\033\\",
            "\033_Gi=31;OK\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(31));
    }

    public void testFeatureQueryReportsSupportedTransmitAndDisplayKeysAndIgnoresPayload() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse("\033_Ga=q,i=31,e=T,U=1,C=1;this is ignored\033\\",
            "\033_Gi=31,e=T,C=1,U=1;OK\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(31));
        assertLinesAre("          ", "          ", "          ", "          ", "          ");
    }

    public void testFeatureQueryReportsImplementedAnimationFrameKeys() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse("\033_Ga=q,i=32,e=f,r=1,X=1\033\\",
            "\033_Gi=32,e=f,r=1,X=1;OK\033\\");
        assertEnteringStringGivesResponse("\033_Ga=q,i=32,e=f,r=1,X=2\033\\",
            "\033_Gi=32,e=f,r=1;OK\033\\");
    }

    public void testFeatureQueryDoesNotInterruptChunkedImageUpload() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=33,m=1,q=2;" + PNG_BASE64_CHUNK_0 + "\033\\", "");
        assertEnteringStringGivesResponse("\033_Ga=q,i=34,e=T,U=1\033\\",
            "\033_Gi=34,e=T,U=1;OK\033\\");
        assertEnteringStringGivesResponse("\033_Gm=0,q=2;" + PNG_BASE64_CHUNK_1 + "\033\\", "");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(33));
    }


    /* Quiet levels (`q=`). */

    public void testQuietLevelsForSuccessResponse() {
        withTerminalSized(10, 5);

        // `q` not passed, so respond.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=1,m=0;" + PNG_BASE64 + "\033\\",
            "\033_Gi=1;OK\033\\");

        // `q=1` suppresses success responses.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=1,m=0,q=1;" + PNG_BASE64 + "\033\\", "");

        // `q=2` suppresses success and error responses.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=1,m=0,q=2;" + PNG_BASE64 + "\033\\", "");
    }

    public void testQuietLevelsForErrorResponse() {
        withTerminalSized(10, 5);

        // `q` not passed, so respond.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=f,i=2,m=0;L3RtcC9pbWc=\033\\",
            "\033_Gi=2;ENOENT:image file not found: /tmp/img\033\\");

        // `q=1` only suppresses success responses, so still respond.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=f,i=2,m=0,q=1;L3RtcC9pbWc=\033\\",
            "\033_Gi=2;ENOENT:image file not found: /tmp/img\033\\");

        // `q=2` suppresses success and error responses.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=f,i=2,m=0,q=2;L3RtcC9pbWc=\033\\", "");
    }

    public void testResponseDoesNotDependOnTheOrderOfTheControlDataKeys() {
        // All the control data is read even if a key is invalid, so that the `i` and `q` keys
        // required to send the response are read regardless of the order the keys are passed in.
        withTerminalSized(10, 5);

        assertEnteringStringGivesResponse("\033_Gq=2,t=f,i=3,a=t,f=100,m=0;L3RtcC9pbWc=\033\\", "");
        assertEnteringStringGivesResponse("\033_Gt=f,q=2,i=3,a=t,f=100,m=0;L3RtcC9pbWc=\033\\", "");
        assertEnteringStringGivesResponse("\033_Gt=f,i=3,q=2,a=t,f=100,m=0;L3RtcC9pbWc=\033\\", "");

        assertEnteringStringGivesResponse("\033_Gt=f,i=3,a=t,f=100,m=0;L3RtcC9pbWc=\033\\",
            "\033_Gi=3;ENOENT:image file not found: /tmp/img\033\\");
    }


    /* Transmitting images (`a=t`). */

    public void testTransmitStoresImageData() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=424242,m=0,q=2;" + PNG_BASE64 + "\033\\", "");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(424242));
    }

    public void testTransmitWithoutImageIdDoesNotStoreImageData() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse("\033_Ga=t,f=100,t=d,m=0;" + PNG_BASE64 + "\033\\", "");
        assertEquals(-1, mTerminal.getKittyImageDataLength(0));
    }

    public void testTransmitDoesNotPaintScreen() {
        withTerminalSized(4, 2)
            .enterString("\033_Ga=t,f=100,t=d,i=1,m=0,q=2;" + PNG_BASE64 + "\033\\")
            .enterString("ok")
            .assertLinesAre("ok  ", "    ");
    }

    public void testTransmitAndDisplayDoesNotCrashWhenBitmapCannotBeCreated() {
        // The android `BitmapFactory` is stubbed out in unit tests, so the image cannot be decoded.
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse(
            "\033_Ga=T,f=100,t=d,i=424242,m=0,c=4,r=2;" + PNG_BASE64 + "\033\\",
            "\033_Gi=424242;EBADPNG:displaying image failed\033\\");

        // The image data is still stored and the screen and cursor are left untouched.
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(424242));
        assertCursorAt(0, 0);
        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    /* Raw pixel data formats (`f=24` and `f=32`). */

    public void testTransmitRawRgbAndRgbaImages() {
        withTerminalSized(20, 4);

        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=24,t=d,i=100,s=1,v=1,m=0;" + RGB_BASE64_1X1 + "\033\\",
            "\033_Gi=100;OK\033\\");
        assertEquals(3, mTerminal.getKittyImageDataLength(100));

        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=24,t=d,i=101,s=2,v=2,m=0;" + RGB_BASE64_2X2 + "\033\\",
            "\033_Gi=101;OK\033\\");
        assertEquals(12, mTerminal.getKittyImageDataLength(101));

        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=32,t=d,i=102,s=1,v=1,m=0;" + RGBA_BASE64_1X1 + "\033\\",
            "\033_Gi=102;OK\033\\");
        assertEquals(4, mTerminal.getKittyImageDataLength(102));

        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=32,t=d,i=103,s=2,v=2,m=0;" + RGBA_BASE64_2X2 + "\033\\",
            "\033_Gi=103;OK\033\\");
        assertEquals(16, mTerminal.getKittyImageDataLength(103));
    }

    public void testRawImageDataLengthMustMatchThePixelDimensions() {
        withTerminalSized(20, 4);

        // `RGB` requires 3 bytes per pixel and `RGBA` requires 4, so data that is too short is
        // rejected once all of it has been received. Data that is too long is rejected as soon as it
        // arrives instead, check
        // `testRawImageWithMoreDataThanTheDeclaredDimensionsIsRejected()`.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=32,t=d,i=104,s=2,v=2,m=0;" + RGB_BASE64_2X2 + "\033\\",
            "\033_Gi=104;EINVAL:image data of length 12 does not match the 16 bytes required for pixel dimensions 2x2\033\\");

        // The `s` and `v` keys are required for the raw formats.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=24,t=d,i=104,m=0;" + RGB_BASE64_2X2 + "\033\\",
            "\033_Gi=104;EINVAL:missing pixel dimensions for image data of length 12\033\\");

        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=24,t=d,i=104,s=2,m=0;" + RGB_BASE64_2X2 + "\033\\",
            "\033_Gi=104;EINVAL:missing pixel dimensions for image data of length 12\033\\");

        assertEquals(-1, mTerminal.getKittyImageDataLength(104));
    }

    public void testRawImageWithoutFormatKeyUsesTheProtocolDefaultFormat() {
        // The protocol defines `f=32` (raw `RGBA`) as the default if the `f` key is not passed.
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse(
            "\033_Ga=t,t=d,i=105,s=1,v=1,m=0;" + RGBA_BASE64_1X1 + "\033\\",
            "\033_Gi=105;OK\033\\");
        assertEquals(4, mTerminal.getKittyImageDataLength(105));
    }

    public void testRawImageExceedingTheMaxImageDataLengthIsRejected() {
        withTerminalSized(20, 4);

        // The pixel dimensions are known before the image data is received for the raw formats, so
        // the limit is checked without having to receive all of the data first. The max pixel
        // dimensions of `32766x32766` `RGBA` are `4.29GB` of pixel data, which also checks that
        // calculating the length does not overflow.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=32,t=d,i=106,s=32766,v=32766,m=0;" + RGBA_BASE64_1X1 + "\033\\",
            "\033_Gi=106;ENOSPC:image data exceeds max length " + KittyImage.IMAGE_DATA__MAX_LENGTH + "\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(106));
    }

    public void testMaxImageDataLengthIsDerivedFromTheMaxBitmapSize() {
        // The limit must match the largest bitmap the terminal can draw, so that an image that could
        // have been displayed is not rejected while it is being received. The limit is in bytes of
        // decoded image data, since the `base64` payload is decoded chunk by chunk instead of being
        // collected as text and decoded at the end.
        assertEquals(TerminalBitmap.MAX_BITMAP_SIZE, KittyImage.IMAGE_DATA__MAX_LENGTH);
        assertTrue(KittyImage.IMAGE_DATA__MAX_LENGTH > 0);

        // A full screen image on a high resolution device must be within the limit, which is
        // `1080x2400` raw `RGBA` for a portrait device.
        assertTrue(1080 * 2400 * 4 <= KittyImage.IMAGE_DATA__MAX_LENGTH);
    }

    /**
     * Decode a `base64` payload that is split into chunks with {@link KittyImage} directly, so that
     * the decoded bytes themselves can be checked instead of only their length. The chunks are
     * processed the same way {@link TerminalEmulator} processes the commands for them.
     *
     * @return Returns the decoded image data, or `null` if it was rejected.
     */
    private byte[] decodeChunkedPayload(String controlData, String... chunks) {
        KittyImage kittyImage = null;

        for (int i = 0; i < chunks.length; i++) {
            boolean isFinalChunk = i == chunks.length - 1;
            StringBuilder apcArgs = new StringBuilder("G" +
                (i == 0 ? controlData + "," : "") + "m=" + (isFinalChunk ? 0 : 1) + ";" + chunks[i]);

            KittyImage chunk = new KittyImage(null);
            int payloadIndex = chunk.readControlData(apcArgs, /* `G` */ 1);
            assertTrue("The control data of chunk " + i + " was rejected", payloadIndex >= 0);

            if (kittyImage == null) {
                kittyImage = chunk;
            } else {
                kittyImage.readContinuationControlData(chunk);
            }

            if (!kittyImage.startImage()) return null;
            for (int index = payloadIndex; index < apcArgs.length(); index++) {
                if (!kittyImage.readImageChar(apcArgs.charAt(index))) return null;
            }
        }

        return kittyImage.finishImage() ? kittyImage.getDecodedImage() : null;
    }

    public void testChunkBoundariesThatAreNotAMultipleOfFourDecodeToTheSameBytes() {
        // Each 4 `base64` characters decode to 3 bytes, so a chunk whose length is not a multiple of
        // 4 leaves bits that must be carried over to the next chunk. The result is compared against
        // the JDK `base64` decoder as an independent reference implementation.
        byte[] expected = Base64.getDecoder().decode(PNG_BASE64);
        assertEquals(PNG_LENGTH, expected.length);

        // The padding is only valid at the very end of the data, so the offsets that would put it in
        // a chunk that is not the final chunk are excluded, which is checked by
        // `testBase64PaddingInANonFinalChunkIsRejected()` instead.
        int paddingIndex = PNG_BASE64.indexOf('=');
        assertTrue(paddingIndex > 0);

        for (int splitIndex = 1; splitIndex < paddingIndex; splitIndex++) {
            byte[] decoded = decodeChunkedPayload("a=t,f=100,t=d",
                PNG_BASE64.substring(0, splitIndex), PNG_BASE64.substring(splitIndex));
            assertNotNull("Split at index " + splitIndex, decoded);
            assertTrue("Split at index " + splitIndex, Arrays.equals(expected, decoded));
        }

        // Three chunks, so that a chunk that is neither the first nor the last carries bits over on
        // both of its boundaries.
        for (int splitIndex = 2; splitIndex < paddingIndex; splitIndex++) {
            byte[] decoded = decodeChunkedPayload("a=t,f=100,t=d",
                PNG_BASE64.substring(0, 1), PNG_BASE64.substring(1, splitIndex), PNG_BASE64.substring(splitIndex));
            assertNotNull("Split at indexes 1 and " + splitIndex, decoded);
            assertTrue("Split at indexes 1 and " + splitIndex, Arrays.equals(expected, decoded));
        }

        // A chunk of a single character at every offset.
        for (int splitIndex = 1; splitIndex < paddingIndex; splitIndex++) {
            byte[] decoded = decodeChunkedPayload("a=t,f=100,t=d",
                PNG_BASE64.substring(0, splitIndex), PNG_BASE64.substring(splitIndex, splitIndex + 1),
                PNG_BASE64.substring(splitIndex + 1));
            assertNotNull("Single character chunk at index " + splitIndex, decoded);
            assertTrue("Single character chunk at index " + splitIndex, Arrays.equals(expected, decoded));
        }
    }

    public void testChunkBoundariesOfRawPixelDataDecodeToTheSameBytes() {
        byte[] expected = Base64.getDecoder().decode(RGB_BASE64_2X2);
        assertEquals(12, expected.length);

        // `RGB_BASE64_2X2` has no padding, so every offset can be split at.
        for (int splitIndex = 1; splitIndex < RGB_BASE64_2X2.length(); splitIndex++) {
            byte[] decoded = decodeChunkedPayload("a=t,f=24,t=d,s=2,v=2",
                RGB_BASE64_2X2.substring(0, splitIndex), RGB_BASE64_2X2.substring(splitIndex));
            assertNotNull("Split at index " + splitIndex, decoded);
            assertTrue("Split at index " + splitIndex, Arrays.equals(expected, decoded));
        }
    }

    public void testChunkBoundariesThroughTheTerminal() {
        // The same as above, but through the actual commands, which also checks that the image is
        // stored with the assembled length.
        int paddingIndex = PNG_BASE64.indexOf('=');
        for (int splitIndex = 1; splitIndex < paddingIndex; splitIndex++) {
            withTerminalSized(20, 4);
            enterString("\033_Ga=t,f=100,t=d,i=400,m=1,q=2;" + PNG_BASE64.substring(0, splitIndex) + "\033\\");
            assertEnteringStringGivesResponse(
                "\033_Gm=0,q=2;" + PNG_BASE64.substring(splitIndex) + "\033\\", "");
            assertEquals("Split at index " + splitIndex, PNG_LENGTH, mTerminal.getKittyImageDataLength(400));
        }

        for (int splitIndex = 1; splitIndex < RGBA_BASE64_2X2.indexOf('='); splitIndex++) {
            withTerminalSized(20, 4);
            enterString("\033_Ga=t,f=32,t=d,i=401,s=2,v=2,m=1,q=2;" + RGBA_BASE64_2X2.substring(0, splitIndex) + "\033\\");
            enterString("\033_Gm=0,q=2;" + RGBA_BASE64_2X2.substring(splitIndex) + "\033\\");
            assertEquals("Split at index " + splitIndex, 16, mTerminal.getKittyImageDataLength(401));
        }
    }

    public void testBase64PaddingInANonFinalChunkIsRejected() {
        withTerminalSized(20, 4);

        // The padding is only valid at the very end of the `base64` data, so a chunk that is not the
        // final chunk must not contain any.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=32,t=d,i=402,s=1,v=1,m=1;" + RGBA_BASE64_1X1 + "\033\\",
            "\033_Gi=402;EBADDATA:base64 padding in a chunk that is not the final chunk\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(402));

        // The same data is accepted if it is the final chunk.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=32,t=d,i=402,s=1,v=1,m=0;" + RGBA_BASE64_1X1 + "\033\\",
            "\033_Gi=402;OK\033\\");
        assertEquals(4, mTerminal.getKittyImageDataLength(402));
    }

    public void testBase64DataAfterThePaddingIsRejected() {
        withTerminalSized(20, 4);

        // Within a single chunk.
        assertEnteringStringGivesResponse("\033_Ga=t,f=24,t=d,i=403,s=1,v=1,m=0;QQ==QQ==\033\\",
            "\033_Gi=403;EBADDATA:base64 data after the padding\033\\");

        // And across chunks, where the first chunk ended with the padding.
        enterString("\033_Ga=t,f=24,t=d,i=403,s=1,v=1,m=1;AQI\033\\");
        assertEnteringStringGivesResponse("\033_Gm=0;D" + "\033\\", "\033_Gi=403;OK\033\\");
    }

    public void testInvalidBase64InAnyChunkIsRejected() {
        withTerminalSized(20, 4);

        // The strict validation must be kept for every chunk, not only the final one.
        assertEnteringStringGivesResponse("\033_Ga=t,f=100,t=d,i=404,m=1;AA!A\033\\",
            "\033_Gi=404;EBADDATA:invalid base64 image data\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(404));

        // A total number of characters that leaves a single character in the final quad.
        enterString("\033_Ga=t,f=100,t=d,i=404,m=1;AAAA\033\\");
        assertEnteringStringGivesResponse("\033_Gm=0;A\033\\",
            "\033_Gi=404;EBADDATA:invalid base64 image data\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(404));
    }

    public void testRawImageWithMoreDataThanTheDeclaredDimensionsIsRejected() {
        withTerminalSized(20, 4);

        // The extra data is rejected as soon as it arrives, so that the memory for it is never
        // allocated for an image that cannot be displayed anyway.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=24,t=d,i=405,s=2,v=2,m=0;" + RGBA_BASE64_2X2 + "\033\\",
            "\033_Gi=405;EINVAL:image data exceeds the 12 bytes required for pixel dimensions 2x2\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(405));
    }

    public void testRawImageMultiChunkTransmitAssemblesPayload() {
        withTerminalSized(20, 4);

        // `RGB_BASE64_2X2` split at 8 characters, which is a multiple of 4 as required.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=24,t=d,i=107,s=2,v=2,m=1;" + RGB_BASE64_2X2.substring(0, 8) + "\033\\", "");
        assertEnteringStringGivesResponse(
            "\033_Gm=0;" + RGB_BASE64_2X2.substring(8) + "\033\\", "\033_Gi=107;OK\033\\");
        assertEquals(12, mTerminal.getKittyImageDataLength(107));
    }


    public void testTransmitAndDisplayWithOnlyColumnsDoesNotHang() {
        // A `c` key without an `r` key results in the aspect ratio of the image being preserved,
        // which requires the image dimensions to be known.
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse(
            "\033_Ga=T,f=100,t=d,i=1,m=0,c=4;" + PNG_BASE64 + "\033\\",
            "\033_Gi=1;EBADPNG:displaying image failed\033\\");
        assertEnteringStringGivesResponse(
            "\033_Ga=T,f=100,t=d,i=1,m=0,r=2;" + PNG_BASE64 + "\033\\",
            "\033_Gi=1;EBADPNG:displaying image failed\033\\");
        assertEnteringStringGivesResponse(
            "\033_Ga=T,f=100,t=d,i=1,m=0;" + PNG_BASE64 + "\033\\",
            "\033_Gi=1;EBADPNG:displaying image failed\033\\");
    }


    /* Chunked transmission (`m=1`/`m=0`). */

    public void testMultiChunkTransmitAssemblesPayload() {
        withTerminalSized(20, 4);

        // No response and nothing stored until the final chunk is received.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=7,m=1,q=2;" + PNG_BASE64_CHUNK_0 + "\033\\", "");
        assertEquals(-1, mTerminal.getKittyImageDataLength(7));

        assertEnteringStringGivesResponse("\033_Gm=0,q=2;" + PNG_BASE64_CHUNK_1 + "\033\\", "");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(7));
    }

    public void testMultiChunkTransmitRespondsOnlyAfterFinalChunk() {
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=7,m=1;" + PNG_BASE64_CHUNK_0 + "\033\\", "");
        assertEnteringStringGivesResponse(
            "\033_Gm=0;" + PNG_BASE64_CHUNK_1 + "\033\\", "\033_Gi=7;OK\033\\");
    }

    public void testMultiChunkTransmitWithoutFinalChunkIsNotProcessed() {
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=7,m=1;" + PNG_BASE64_CHUNK_0 + "\033\\", "");

        // The image is never completed, so it is never stored and no response is ever sent.
        assertEquals(-1, mTerminal.getKittyImageDataLength(7));
        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
        assertEquals("", mOutput.getOutputAndClear());
    }

    public void testInterleavedTextDuringChunkedTransferDoesNotCorruptState() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=7,m=1,q=2;" + PNG_BASE64_CHUNK_0 + "\033\\");

        // Printing text between the chunks of an image is a protocol violation, but the text must
        // still be printed and the image must still be received correctly.
        enterString("hello");
        enterString("\033_Gm=0,q=2;" + PNG_BASE64_CHUNK_1 + "\033\\");

        assertLinesAre("hello               ", "                    ",
            "                    ", "                    ");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(7));
        assertEquals("", mOutput.getOutputAndClear());
    }

    public void testInterleavedEscapeSequenceDuringChunkedTransferDoesNotCorruptState() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=7,m=1,q=2;" + PNG_BASE64_CHUNK_0 + "\033\\");

        // A `CSI` sequence, an unsupported `APC` command and an `OSC` command between the chunks.
        enterString("\033[2;3H\033_unrelated\033\\\033]0;title\033\\");
        enterString("\033_Gm=0,q=2;" + PNG_BASE64_CHUNK_1 + "\033\\");

        assertCursorAt(1, 2);
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(7));
        assertEquals("", mOutput.getOutputAndClear());
    }

    public void testNewCommandDuringChunkedTransferDropsIncompleteImage() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=7,m=1,q=2;" + PNG_BASE64_CHUNK_0 + "\033\\");

        // A command that passes the `a` key is always a new command, never a continuation chunk.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=8,m=0,q=2;" + PNG_BASE64 + "\033\\", "");

        assertEquals(-1, mTerminal.getKittyImageDataLength(7));
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(8));
    }

    public void testContinuationChunkWithUnexpectedKeysIgnoresThemGracefully() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=7,m=1,q=2;" + PNG_BASE64_CHUNK_0 + "\033\\");

        // A continuation chunk that re-passes keys is a protocol violation. Since it passes the `a`
        // key it is treated as a new command, which drops the incomplete image, and the payload of
        // the new command is not valid image data on its own. The `f` key is not passed either, so
        // the protocol default of raw `RGBA` pixel data applies, whose dimensions are missing.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,i=999,m=0;" + PNG_BASE64_CHUNK_1 + "\033\\",
            "\033_Gi=999;EINVAL:missing pixel dimensions for image data of length 40\033\\");

        assertEquals(-1, mTerminal.getKittyImageDataLength(7));
        assertEquals(-1, mTerminal.getKittyImageDataLength(999));
        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    public void testContinuationChunkWithoutPendingImageIsIgnored() {
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse("\033_Gm=0,q=2;" + PNG_BASE64 + "\033\\", "");
        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }


    /* Invalid payloads and control data. */

    public void testInvalidBase64PayloadRespondsError() {
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=9,m=0;AA!AAAAA\033\\",
            "\033_Gi=9;EBADDATA:invalid base64 image data\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(9));

        // A `base64` string of a length that cannot encode any byte is invalid as well.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=9,m=0;AAAAA\033\\",
            "\033_Gi=9;EBADDATA:invalid base64 image data\033\\");

        // An empty payload cannot be decoded into an image.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=9,m=0;\033\\",
            "\033_Gi=9;EBADDATA:empty image data\033\\");
    }

    public void testInvalidBase64PaddingIsRejected() {
        withTerminalSized(20, 4);

        // More than two padding characters, and a total length that is not a multiple of four.
        assertEnteringStringGivesResponse("\033_Ga=t,f=24,t=d,i=9,s=1,v=1,m=0;QQ====\033\\",
            "\033_Gi=9;EBADDATA:invalid base64 image data\033\\");
        assertEnteringStringGivesResponse("\033_Ga=t,f=24,t=d,i=9,s=1,v=1,m=0;QQ=\033\\",
            "\033_Gi=9;EBADDATA:invalid base64 image data\033\\");
        assertEnteringStringGivesResponse("\033_Ga=t,f=24,t=d,i=9,s=1,v=1,m=0;=\033\\",
            "\033_Gi=9;EBADDATA:invalid base64 image data\033\\");

        // Valid padding, and the unpadded form which clients are allowed to send.
        assertEnteringStringGivesResponse("\033_Ga=t,f=32,t=d,i=9,s=1,v=1,m=0;" + RGBA_BASE64_1X1 + "\033\\",
            "\033_Gi=9;OK\033\\");
        assertEnteringStringGivesResponse("\033_Ga=t,f=32,t=d,i=9,s=1,v=1,m=0;AQIDBA\033\\",
            "\033_Gi=9;OK\033\\");
    }

    public void testMalformedControlDataIsRejected() {
        withTerminalSized(20, 4);

        // A key without a `=` and a value. The image id was read before the malformed key, so it
        // can be used to match the error response with the command.
        assertEnteringStringGivesResponse("\033_Ga=t,i=10,X;" + PNG_BASE64 + "\033\\",
            "\033_Gi=10;EINVAL:malformed control data\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(10));

        // The remaining keys are read even if the malformed key comes before them.
        assertEnteringStringGivesResponse("\033_GX,i=10;" + PNG_BASE64 + "\033\\",
            "\033_Gi=10;EINVAL:malformed control data\033\\");
        assertEnteringStringGivesResponse("\033_GX,i=10,q=2;" + PNG_BASE64 + "\033\\", "");

        // A key with an empty value.
        assertEnteringStringGivesResponse("\033_Ga=t,i=10,c=;" + PNG_BASE64 + "\033\\",
            "\033_Gi=10;EINVAL:invalid columns\033\\");

        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    public void testUnknownActionRespondsError() {
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse("\033_Ga=X,i=11;\033\\",
            "\033_Gi=11;ENOTSUP:unsupported action\033\\");

        // The `a=f` (frame), `a=a` (animate) and `a=c` (compose) actions are supported and require
        // a previously transmitted image.
        assertEnteringStringGivesResponse("\033_Ga=f,i=11;\033\\",
            "\033_Gi=11;ENOENT:no image transmitted for image id\033\\");
        assertEnteringStringGivesResponse("\033_Ga=a,i=11;\033\\",
            "\033_Gi=11;ENOENT:no image transmitted for image id\033\\");
        assertEnteringStringGivesResponse("\033_Ga=c,i=11;\033\\",
            "\033_Gi=11;ENOENT:no image transmitted for image id\033\\");

        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }


    /* Displaying an already transmitted image (`a=p`). */

    public void testPutUsesTheStoredImageWithoutRetransmittingIt() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=200,m=0,q=2;" + PNG_BASE64 + "\033\\");

        // The image data is not sent again, so a failure to display it can only come from the stored
        // image being looked up and used. Creating the bitmap always fails in unit tests.
        assertEnteringStringGivesResponse("\033_Ga=p,i=200,p=1,c=4,r=2,z=0,C=1\033\\",
            "\033_Gi=200,p=1;EBADPNG:displaying image failed\033\\");

        // The stored image is kept so that it can be displayed again.
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(200));
    }

    public void testPutForUnknownImageIdRespondsError() {
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse("\033_Ga=p,i=201,p=1,c=4,r=2,C=1\033\\",
            "\033_Gi=201,p=1;ENOENT:no image transmitted for image id\033\\");

        // The image data is freed by a `d=I` delete, after which it cannot be displayed again.
        enterString("\033_Ga=t,f=100,t=d,i=201,m=0,q=2;" + PNG_BASE64 + "\033\\");
        enterString("\033_Ga=d,d=I,i=201,q=2\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=201,p=1,C=1\033\\",
            "\033_Gi=201,p=1;ENOENT:no image transmitted for image id\033\\");
    }

    public void testPutWithoutImageIdIsIgnored() {
        withTerminalSized(20, 4);
        // No response can be sent without an image id, so only check that nothing breaks.
        assertEnteringStringGivesResponse("\033_Ga=p,p=1,c=4,r=2,C=1\033\\", "");
        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    /* Source rectangles (`x=`, `y=`, `w=` and `h=`). */

    public void testSourceRectangleWithinTheImageIsAccepted() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=32,t=d,i=300,s=2,v=2,m=0,q=2;" + RGBA_BASE64_2X2 + "\033\\");

        // Creating the bitmap always fails in unit tests, so reaching `EBADPNG` means the source
        // rectangle passed validation and the placement was attempted.
        assertEnteringStringGivesResponse("\033_Ga=p,i=300,p=1,x=0,y=0,w=1,h=1,c=1,r=1,C=1\033\\",
            "\033_Gi=300,p=1;EBADPNG:displaying image failed\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=300,p=1,x=1,y=1,w=1,h=1,c=1,r=1,C=1\033\\",
            "\033_Gi=300,p=1;EBADPNG:displaying image failed\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=300,p=1,x=0,y=0,w=2,h=2,c=2,r=2,C=1\033\\",
            "\033_Gi=300,p=1;EBADPNG:displaying image failed\033\\");

        // The `w` and `h` keys default to the rest of the image after the `x` and `y` offset.
        assertEnteringStringGivesResponse("\033_Ga=p,i=300,p=1,x=1,y=1,c=1,r=1,C=1\033\\",
            "\033_Gi=300,p=1;EBADPNG:displaying image failed\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=300,p=1,x=1,c=1,r=2,C=1\033\\",
            "\033_Gi=300,p=1;EBADPNG:displaying image failed\033\\");
    }

    public void testSourceRectangleOutsideTheImageIsRejected() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=32,t=d,i=301,s=2,v=2,m=0,q=2;" + RGBA_BASE64_2X2 + "\033\\");

        // The width extends past the right edge of the image.
        assertEnteringStringGivesResponse("\033_Ga=p,i=301,p=1,x=1,y=0,w=2,h=1,c=1,r=1,C=1\033\\",
            "\033_Gi=301,p=1;EINVAL:source rectangle x 1 and width 2 exceed image width 2\033\\");

        // The height extends past the bottom edge of the image.
        assertEnteringStringGivesResponse("\033_Ga=p,i=301,p=1,x=0,y=1,w=1,h=2,c=1,r=1,C=1\033\\",
            "\033_Gi=301,p=1;EINVAL:source rectangle y 1 and height 2 exceed image height 2\033\\");

        // The offset itself is outside the image.
        assertEnteringStringGivesResponse("\033_Ga=p,i=301,p=1,x=2,y=0,c=1,r=1,C=1\033\\",
            "\033_Gi=301,p=1;EINVAL:source rectangle x 2 is outside image width 2\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=301,p=1,x=0,y=2,c=1,r=1,C=1\033\\",
            "\033_Gi=301,p=1;EINVAL:source rectangle y 2 is outside image height 2\033\\");

        // A source rectangle far larger than the image.
        assertEnteringStringGivesResponse("\033_Ga=p,i=301,p=1,x=0,y=0,w=100,h=100,c=4,r=4,C=1\033\\",
            "\033_Gi=301,p=1;EINVAL:source rectangle x 0 and width 100 exceed image width 2\033\\");

        // The image is not deleted by a rejected placement.
        assertEquals(16, mTerminal.getKittyImageDataLength(301));
        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    public void testSourceRectangleIsValidatedForTransmitAndDisplayAsWell() {
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse(
            "\033_Ga=T,f=24,t=d,i=302,s=2,v=2,x=1,y=0,w=2,h=1,c=1,r=1,m=0;" + RGB_BASE64_2X2 + "\033\\",
            "\033_Gi=302;EINVAL:source rectangle x 1 and width 2 exceed image width 2\033\\");

        // The image is still transmitted and stored even though the placement was rejected.
        assertEquals(12, mTerminal.getKittyImageDataLength(302));
    }

    public void testSourceRectangleKeyValuesAreValidated() {
        withTerminalSized(20, 4);

        // The `w` and `h` keys cannot be `0`, since a source rectangle must cover at least one pixel.
        assertEnteringStringGivesResponse("\033_Ga=p,i=303,w=0\033\\",
            "\033_Gi=303;EINVAL:invalid source rectangle width\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=303,h=0\033\\",
            "\033_Gi=303;EINVAL:invalid source rectangle height\033\\");

        // Negative and out of range values.
        assertEnteringStringGivesResponse("\033_Ga=p,i=303,x=-1\033\\",
            "\033_Gi=303;EINVAL:invalid source rectangle x\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=303,y=99999\033\\",
            "\033_Gi=303;EINVAL:invalid source rectangle y\033\\");
    }

    public void testSourceRectangleIsValidatedForPngFromIhdr() {
        // `PNG_BASE64` is a 1x1 PNG. Its dimensions are parsed from the PNG IHDR chunk even when
        // `s` and `v` are omitted, so out-of-bounds source rectangles are rejected with `EINVAL`.
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=304,m=0,q=2;" + PNG_BASE64 + "\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=304,p=1,x=0,y=0,w=100,h=100,c=4,r=4,C=1\033\\",
            "\033_Gi=304,p=1;EINVAL:source rectangle x 0 and width 100 exceed image width 1\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=304,p=1,x=0,y=0,w=1,h=1,c=4,r=4,C=1\033\\",
            "\033_Gi=304,p=1;EBADPNG:displaying image failed\033\\");
    }

    public void testParsePngDimensions() {
        byte[] pngBytes = java.util.Base64.getDecoder().decode(PNG_BASE64);
        int[] dims = KittyImage.parsePngDimensions(pngBytes);
        assertNotNull(dims);
        assertEquals(1, dims[0]);
        assertEquals(1, dims[1]);
        assertNull(KittyImage.parsePngDimensions(new byte[] {1, 2, 3}));
    }

    public void testDeleteAllPreservesScrollbackPlacements() {
        withTerminalSized(10, 3);
        TerminalBuffer screen = mTerminal.getScreen();
        screen.setChar(0, 0, '+', TextStyle.encodeTerminalBitmap(0, 0, 0));
        TerminalBitmap tbScrollback = new TerminalBitmap(null, 0, null, 10, 20, 1, null);
        tbScrollback.setKittyImage(501, 0, 1);
        screen.addTerminalBitmap(tbScrollback);

        // Scroll row 0 into transcript/scrollback.
        enterString("\n\n\n");
        screen.setChar(0, 0, '+', TextStyle.encodeTerminalBitmap(1, 0, 0));
        TerminalBitmap tbVisible = new TerminalBitmap(null, 1, null, 10, 20, 1, null);
        tbVisible.setKittyImage(502, 0, 1);
        screen.addTerminalBitmap(tbVisible);

        enterString("\033_Ga=d,d=a,q=2\033\\");

        // Visible placement (502) is deleted, scrollback placement (501) is preserved.
        assertFalse(screen.hasAnyKittyPlacementForImage(502));
        assertTrue(screen.hasAnyKittyPlacementForImage(501));
    }

    public void testResizeClipsBitmapCellsInsteadOfWrapping() {
        withTerminalSized(6, 3);
        TerminalBuffer screen = mTerminal.getScreen();
        for (int col = 0; col < 5; col++) {
            screen.setChar(col, 0, '+', TextStyle.encodeTerminalBitmap(0, col, 0));
        }
        enterString("\r\na");

        mTerminal.resize(3, 3, 20, 40);

        // Bitmap cells on row 0 beyond column 2 must be clipped, not wrapped onto row 1.
        for (int col = 0; col < 3; col++) {
            assertTrue(TextStyle.isTerminalBitmap(screen.getStyleAt(0, col)));
        }
        assertFalse(TextStyle.isTerminalBitmap(screen.getStyleAt(1, 0)));
        assertLinesAre("+++", "a  ", "   ");
    }

    public void testSynchronizedOutputDecsetAndDecrqm2026() {
        withTerminalSized(20, 4);
        assertFalse(mTerminal.isSynchronizedOutput());
        assertEnteringStringGivesResponse("\033[?2026$p", "\033[?2026;2$y");

        enterString("\033[?2026h");
        assertTrue(mTerminal.isSynchronizedOutput());
        assertEnteringStringGivesResponse("\033[?2026$p", "\033[?2026;1$y");

        enterString("\033[?2026l");
        assertFalse(mTerminal.isSynchronizedOutput());
        assertEnteringStringGivesResponse("\033[?2026$p", "\033[?2026;2$y");
    }


    public void testPutDoesNotMoveTheCursorForCursorMovementPolicyOne() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=202,m=0,q=2;" + PNG_BASE64 + "\033\\");
        enterString("\033[2;3H");
        assertCursorAt(1, 2);

        // This is the sequence herdr sends, which positions the cursor itself beforehand.
        enterString("\033_Ga=p,i=202,p=1,c=4,r=2,z=0,C=1,q=2\033\\");
        assertCursorAt(1, 2);
        assertEquals("", mOutput.getOutputAndClear());
    }

    public void testUnknownKeysAreIgnored() {
        withTerminalSized(20, 4);

        // The `z` (z-index), `U` (unicode placeholder), `X` and `Y` (cell pixel offset) keys are
        // ignored, as are keys that are not part of the protocol at all.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=12,m=0,z=1,U=1,X=3,Y=4,Z=9;" + PNG_BASE64 + "\033\\",
            "\033_Gi=12;OK\033\\");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(12));

        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    public void testUnsupportedTransmissionMediumsAndCompressionRespondError() {
        withTerminalSized(20, 4);

        // Missing file / temp file / shared memory path returns ENOENT.
        enterString("\033_Ga=T,f=100,t=f,i=13,m=0;L3RtcC9ub3Rfc2VlbjEyMzQ1\033\\");
        assertTrue(mOutput.getOutputAndClear().startsWith("\033_Gi=13;ENOENT:"));
        enterString("\033_Ga=T,f=100,t=t,i=13,m=0;L3RtcC9ub3Rfc2VlbjEyMzQ1\033\\");
        assertTrue(mOutput.getOutputAndClear().startsWith("\033_Gi=13;ENOENT:"));
        enterString("\033_Ga=T,f=100,t=s,i=13,m=0;L3RtcC9ub3Rfc2VlbjEyMzQ1\033\\");
        assertTrue(mOutput.getOutputAndClear().startsWith("\033_Gi=13;ENOENT:"));

        // Invalid compression type.
        assertEnteringStringGivesResponse("\033_Ga=T,f=100,t=d,o=x,i=13,m=0;" + PNG_BASE64 + "\033\\",
            "\033_Gi=13;EINVAL:invalid compression\033\\");

        // An image format that is not part of the protocol at all.
        assertEnteringStringGivesResponse("\033_Ga=T,f=50,t=d,i=13,m=0;" + PNG_BASE64 + "\033\\",
            "\033_Gi=13;EINVAL:invalid image format\033\\");

        assertEquals(-1, mTerminal.getKittyImageDataLength(13));
        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    public void testImageIdRangeIsValidated() {
        withTerminalSized(20, 4);

        // Image ids are 32-bit unsigned integers, so the max value is accepted.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=4294967295,m=0;" + PNG_BASE64 + "\033\\",
            "\033_Gi=4294967295;OK\033\\");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(4294967295L));

        // One more than the max value is rejected. No response is sent since the image id required
        // to match the response with the command could not be read.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=4294967296,m=0;" + PNG_BASE64 + "\033\\", "");
        assertEquals(-1, mTerminal.getKittyImageDataLength(4294967296L));

        // A value with more digits than any 32-bit unsigned integer must not overflow.
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=99999999999999999999,m=0;" + PNG_BASE64 + "\033\\", "");
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=100,t=d,i=-1,m=0;" + PNG_BASE64 + "\033\\", "");

        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    public void testExtremePlacementSizeIsRejected() {
        withTerminalSized(20, 4);

        // The x and y coordinates of a bitmap cell are stored in 12 bits each, so a placement
        // cannot be larger than `4095` cells in either direction.
        assertEnteringStringGivesResponse(
            "\033_Ga=T,f=100,t=d,i=14,m=0,c=4096,r=1;" + PNG_BASE64 + "\033\\",
            "\033_Gi=14;EINVAL:invalid columns\033\\");
        assertEnteringStringGivesResponse(
            "\033_Ga=T,f=100,t=d,i=14,m=0,c=1,r=99999;" + PNG_BASE64 + "\033\\",
            "\033_Gi=14;EINVAL:invalid rows\033\\");

        // A placement that is within the limits but far larger than the screen and the max bitmap
        // size must be handled without crashing.
        assertEnteringStringGivesResponse(
            "\033_Ga=T,f=100,t=d,i=14,m=0,c=4095,r=4095;" + PNG_BASE64 + "\033\\",
            "\033_Gi=14;EBADPNG:displaying image failed\033\\");

        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    public void testSingleCommandWithLargeImageDataIsSupported() {
        // The protocol recommends that clients split the image data into chunks of at most 4096
        // bytes, but that is not a requirement, and a client may send an entire image with a single
        // command. The image data is decoded as it is received, so the size is not limited.
        // This is `128x128` raw `RGBA`, which is `65536` bytes of image data and `87384` characters
        // of `base64`, far more than the args buffer of a command can hold.
        StringBuilder payload = new StringBuilder();
        for (int i = 0; i < 21845; i++) {
            payload.append("AAAA");
        }
        payload.append("AA==");
        assertEquals(87384, payload.length());

        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse(
            "\033_Ga=t,f=32,t=d,i=500,s=128,v=128,m=0;" + payload + "\033\\",
            "\033_Gi=500;OK\033\\");
        assertEquals(128 * 128 * 4, mTerminal.getKittyImageDataLength(500));

        // Nothing of the image data was printed on the terminal.
        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    public void testUnterminatedCommandWithLargeImageDataDoesNotPrintOnScreen() {
        withTerminalSized(4, 4);
        enterString("\033_Ga=t,f=100,t=d,i=15,m=0,q=2;");

        // The command is never terminated with `ESC \`, so all of the data is received as the image
        // data of the command and must not be printed as text.
        StringBuilder payload = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            payload.append('A');
        }
        for (int i = 0; i < 70; i++) {
            enterString(payload.toString());
        }

        assertLinesAre("    ", "    ", "    ", "    ");
        assertEquals(-1, mTerminal.getKittyImageDataLength(15));
        assertEquals("", mOutput.getOutputAndClear());

        // The terminal is not left in a broken state once the command is terminated.
        enterString("\033\\");
        enterString("ok").assertLinesAre("ok  ", "    ", "    ", "    ");
    }

    public void testCommandWithControlDataLongerThanTheMaxLengthIsDiscarded() {
        withTerminalSized(4, 4);

        // The control data of a command is stored in the args buffer, so a command that never sends
        // the `;` that ends it is discarded instead of being printed as text.
        StringBuilder controlData = new StringBuilder("\033_G");
        for (int i = 0; i < 1000; i++) {
            controlData.append("a=t,");
        }
        enterString(controlData.toString());

        assertLinesAre("    ", "    ", "    ", "    ");
        assertEquals("", mOutput.getOutputAndClear());

        // The rest of the command is discarded as well, including a payload.
        enterString(";AAAAAAAA\033\\");
        enterString("ok").assertLinesAre("ok  ", "    ", "    ", "    ");
    }


    /* Deleting images (`a=d`). */

    public void testDeleteWithoutDeleteModeRespondsOk() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=16,m=0,q=2;" + PNG_BASE64 + "\033\\");

        // The `d` key defaults to `d=a`, which only deletes placements and keeps the image data.
        assertEnteringStringGivesResponse("\033_Ga=d,i=16\033\\", "\033_Gi=16;OK\033\\");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(16));

        // This is what the herdr-browser plugin sends.
        assertEnteringStringGivesResponse("\033_Ga=d,i=16,q=2\033\\", "");
    }

    /**
     * Create a placement of a kitty graphics image directly instead of by sending an `a=T` or `a=p`
     * command, since the android `Bitmap` class required to create one is not available in unit
     * tests. The {@link TerminalBitmap} is created without a bitmap, which is enough to cover
     * everything that operates on placements after they have been created.
     *
     * @param bitmapNum The bitmap number to create the placement with, which must not already be in
     *                  use, so the placements must be created with `0`, `1`, `2`, ... in order.
     * @param isKittyImage Whether the placement is of a kitty graphics image, so that a sixel or
     *                     iTerm image can be created as well.
     */
    private void addPlacement(int bitmapNum, boolean isKittyImage, long imageId, long placementId,
                              int row, int column, int columns) {
        TerminalBuffer screen = mTerminal.getScreen();

        TerminalBitmap terminalBitmap = new TerminalBitmap(null, bitmapNum, /* bitmap */ null,
            INITIAL_CELL_WIDTH_PIXELS, INITIAL_CELL_HEIGHT_PIXELS, /* scrollLines */ 1,
            new int[] {1, columns});
        if (isKittyImage) {
            terminalBitmap.setKittyImage(imageId, KittyImage.IMAGE_NUMBER__NONE, placementId);
        }
        screen.addTerminalBitmap(terminalBitmap);

        for (int i = 0; i < columns; i++) {
            screen.setChar(column + i, row, '+', TextStyle.encodeTerminalBitmap(bitmapNum, i, 0));
        }
    }

    /** Whether a {@link TerminalBitmap} is still loaded for a bitmap number. */
    private boolean hasBitmap(int bitmapNum) {
        return mTerminal.getScreen().getTerminalBitmap(TextStyle.encodeTerminalBitmap(bitmapNum, 0, 0)) != null;
    }

    /** Whether the row still contains any {@link TerminalBitmap} cell. */
    private boolean hasBitmapInRow(int row) {
        TerminalBuffer screen = mTerminal.getScreen();
        return screen.mLines[screen.externalToInternalRow(row)].mHasTerminalBitmap;
    }

    public void testDeleteKittyImagePlacementsClearsTheCellsOfThePlacements() {
        withTerminalSized(6, 4);

        addPlacement(/* bitmapNum */ 0, /* isKittyImage */ true, /* imageId */ 1, /* placementId */ 1, /* row */ 0, /* column */ 0, /* columns */ 2);
        addPlacement(1, true, 1, 2, 1, 0, 2);
        addPlacement(2, true, 2, 1, 2, 0, 2);
        // A sixel or iTerm image, which a kitty graphics delete must never remove.
        addPlacement(3, false, 0, 0, 3, 0, 2);

        assertLinesAre("++    ", "++    ", "++    ", "++    ");
        assertTrue(hasBitmapInRow(0));

        // Only the placement of the placement id passed with the `p` key is deleted.
        mTerminal.getScreen().deleteKittyImagePlacements(1, 2);
        assertLinesAre("++    ", "      ", "++    ", "++    ");
        assertTrue(hasBitmap(0));
        assertFalse(hasBitmap(1));
        assertTrue(hasBitmap(2));
        assertTrue(hasBitmap(3));
        assertTrue(hasBitmapInRow(0));
        assertFalse(hasBitmapInRow(1));

        // All the placements of the image are deleted if the `p` key is not passed.
        mTerminal.getScreen().deleteKittyImagePlacements(1, KittyImage.PLACEMENT_ID__NONE);
        assertLinesAre("      ", "      ", "++    ", "++    ");
        assertFalse(hasBitmap(0));
        assertTrue(hasBitmap(2));
        assertTrue(hasBitmap(3));
        assertFalse(hasBitmapInRow(0));

        // Deleting all the kitty graphics placements must not remove the sixel or iTerm image.
        mTerminal.getScreen().deleteAllKittyImagePlacements();
        assertLinesAre("      ", "      ", "      ", "++    ");
        assertFalse(hasBitmap(2));
        assertTrue(hasBitmap(3));
        assertTrue(hasBitmapInRow(3));
    }

    /*
     * The cursor movement after an image.
     *
     * The android `Bitmap` class is not available in unit tests, so an image is never actually placed
     * and `TerminalEmulator.moveCursorAfterTerminalBitmap()` is never reached through a command.
     * It is called directly with the cursor delta a placement would have returned instead, which is
     * the number of rows the image covers as the first value and the number of columns as the second.
     */

    public void testCursorAfterImageThatEndsExactlyAtTheLastColumn() {
        // An image that ends exactly at the last column of the screen fits on the last row it covers,
        // so the cursor must be left on that row at the column after the image, which is the column
        // past the end of the screen. Note that the condition for this was `col < mColumns - 1` in the
        // sixel and iTerm image code this is shared with, which treated such an image as not fitting.
        withTerminalSized(56, 20);

        // A single row image in the columns 53 and 54 of a 56 column screen ends at the last column.
        placeCursorAndAssert(2, 53);
        mTerminal.moveCursorAfterTerminalBitmap(new int[] {1, 2});
        assertCursorAt(2, 55);

        // A two row image ends on the row below the row it started on.
        placeCursorAndAssert(8, 53);
        mTerminal.moveCursorAfterTerminalBitmap(new int[] {2, 2});
        assertCursorAt(9, 55);
    }

    public void testCursorAfterImageThatDoesNotFitOnTheLastColumn() {
        // An image that ends past the last column of the screen does not fit, so the cursor is wrapped
        // to the first column of the row after the image.
        withTerminalSized(56, 20);

        // A single row image in the columns 54 and 55 of a 56 column screen ends past the last column.
        placeCursorAndAssert(2, 54);
        mTerminal.moveCursorAfterTerminalBitmap(new int[] {1, 2});
        assertCursorAt(3, 0);

        placeCursorAndAssert(8, 54);
        mTerminal.moveCursorAfterTerminalBitmap(new int[] {2, 2});
        assertCursorAt(10, 0);
    }

    public void testCursorAfterImageThatEndsBeforeTheLastColumn() {
        // The common case, where the cursor is left on the last row the image covers.
        withTerminalSized(56, 20);

        placeCursorAndAssert(2, 0);
        mTerminal.moveCursorAfterTerminalBitmap(new int[] {1, 4});
        assertCursorAt(2, 4);

        placeCursorAndAssert(8, 10);
        mTerminal.moveCursorAfterTerminalBitmap(new int[] {3, 4});
        assertCursorAt(10, 14);
    }

    public void testUnreferencedTerminalBitmapsAreReleasedWhenTheirCellsAreOverwritten() {
        // A placement that displays a new image at the position of a previous one overwrites its
        // cells, which leaves the bitmap of the previous one unreferenced and it must be released
        // without waiting for the throttled garbage collection, otherwise a client that streams a
        // pane at frame rate keeps every frame in memory.
        withTerminalSized(6, 3);
        TerminalBuffer screen = mTerminal.getScreen();

        addPlacement(/* bitmapNum */ 0, /* isKittyImage */ true, /* imageId */ 1, /* placementId */ 1, /* row */ 0, /* column */ 0, /* columns */ 2);
        addPlacement(1, true, 1, 2, 1, 0, 2);
        addPlacement(2, false, 0, 0, 2, 0, 2);
        assertTrue(hasBitmap(0));
        assertTrue(hasBitmap(1));
        assertTrue(hasBitmap(2));

        // Nothing is released while every bitmap is still referenced by a cell.
        Set<Integer> bitmapNums = new HashSet<>(Arrays.asList(0, 1, 2));
        screen.releaseUnreferencedTerminalBitmaps(bitmapNums);
        assertTrue(hasBitmap(0));
        assertTrue(hasBitmap(1));
        assertTrue(hasBitmap(2));

        // Overwrite the cells of the first placement, like a new placement at the same position does.
        screen.setChar(0, 0, 'a', TextStyle.NORMAL);
        screen.setChar(1, 0, 'b', TextStyle.NORMAL);

        screen.releaseUnreferencedTerminalBitmaps(new HashSet<>(Arrays.asList(0, 1, 2)));
        assertFalse(hasBitmap(0));
        assertTrue(hasBitmap(1));
        assertTrue(hasBitmap(2));

        // A `null` or empty set of candidates is a no operation.
        screen.releaseUnreferencedTerminalBitmaps(null);
        screen.releaseUnreferencedTerminalBitmaps(new HashSet<Integer>());
        assertTrue(hasBitmap(1));
        assertTrue(hasBitmap(2));
    }

    public void testReferencedTerminalBitmapsInTheTranscriptAreNotReleased() {
        // A bitmap that is only referenced by a row that has scrolled into the transcript must not be
        // released, since it is still drawn when the transcript is scrolled back to.
        withTerminalSized(6, 2);
        addPlacement(0, true, 1, 1, 0, 0, 2);
        assertTrue(hasBitmap(0));

        // Scroll the placement off the screen and into the transcript.
        enterString("\033[2;1H\r\n\r\n");
        assertTrue(mTerminal.getScreen().getActiveTranscriptRows() > 0);

        mTerminal.getScreen().releaseUnreferencedTerminalBitmaps(new HashSet<>(Arrays.asList(0)));
        assertTrue(hasBitmap(0));
    }

    public void testDeleteAllKittyImagePlacementsDeletesPlacementsWithoutAnImageId() {
        // A placement created by a command that did not pass the `i` key can only be deleted with a
        // `d=a` or `d=A` delete, so it must not be treated as a placement of a non kitty image.
        withTerminalSized(6, 2);
        addPlacement(0, true, KittyImage.IMAGE_ID__NONE, KittyImage.PLACEMENT_ID__NONE, 0, 0, 2);
        addPlacement(1, false, 0, 0, 1, 0, 2);
        assertLinesAre("++    ", "++    ");

        mTerminal.getScreen().deleteAllKittyImagePlacements();
        assertLinesAre("      ", "++    ");
        assertFalse(hasBitmap(0));
        assertTrue(hasBitmap(1));
    }

    public void testDeleteAllKittyImagePlacementsWithoutAnyPlacementDoesNothing() {
        withTerminalSized(6, 2);
        addPlacement(0, false, 0, 0, 0, 0, 2);
        assertLinesAre("++    ", "      ");

        mTerminal.getScreen().deleteAllKittyImagePlacements();
        mTerminal.getScreen().deleteKittyImagePlacements(1, 1);
        assertLinesAre("++    ", "      ");
        assertTrue(hasBitmap(0));
    }

    public void testDeleteByIdKeepsOrFreesImageData() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=17,m=0,q=2;" + PNG_BASE64 + "\033\\");
        enterString("\033_Ga=t,f=100,t=d,i=18,m=0,q=2;" + PNG_BASE64 + "\033\\");

        // The lowercase `d=i` only deletes the placements of the image and keeps its data.
        assertEnteringStringGivesResponse("\033_Ga=d,d=i,i=17\033\\", "\033_Gi=17;OK\033\\");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(17));

        // The uppercase `d=I` also frees the image data, and only for the image id passed.
        assertEnteringStringGivesResponse("\033_Ga=d,d=I,i=17\033\\", "\033_Gi=17;OK\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(17));
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(18));
    }

    public void testDeleteAllFreesImageDataOnlyForUppercaseDeleteMode() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=19,m=0,q=2;" + PNG_BASE64 + "\033\\");
        enterString("\033_Ga=t,f=100,t=d,i=20,m=0,q=2;" + PNG_BASE64 + "\033\\");

        assertEnteringStringGivesResponse("\033_Ga=d,d=a,i=19\033\\", "\033_Gi=19;OK\033\\");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(19));
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(20));

        assertEnteringStringGivesResponse("\033_Ga=d,d=A,i=19\033\\", "\033_Gi=19;OK\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(19));
        assertEquals(-1, mTerminal.getKittyImageDataLength(20));
    }

    public void testRetransmitReplacesOldPlacements() {
        withTerminalSized(6, 2);
        enterString("\033_Ga=t,f=100,t=d,i=45,m=0,q=2;" + PNG_BASE64 + "\033\\");
        addPlacement(0, true, 45, 1, 0, 0, 2);
        assertLinesAre("++    ", "      ");

        enterString("\033_Ga=t,f=100,t=d,i=45,m=0,q=2;" + PNG_BASE64 + "\033\\");
        assertLinesAre("      ", "      ");
        assertFalse(hasBitmap(0));
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(45));
    }

    public void testDeleteAllVisiblePlacementsKeepsVirtualPlacements() {
        withTerminalSized(6, 2);
        enterString("\033_Ga=T,f=100,t=d,i=46,U=1,q=2;" + PNG_BASE64 + "\033\\");
        assertNotNull(mTerminal.getKittyVirtualPlacement(46, 0));

        enterString("\033_Ga=d,d=a,i=46,q=2\033\\");
        assertNotNull(mTerminal.getKittyVirtualPlacement(46, 0));
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(46));

        enterString("\033_Ga=d,d=i,i=46,q=2\033\\");
        assertNull(mTerminal.getKittyVirtualPlacement(46, 0));
    }

    public void testDeleteOfUnknownImageIdRespondsOk() {
        withTerminalSized(20, 4);

        // Deleting an image that does not exist is not an error as per the protocol.
        assertEnteringStringGivesResponse("\033_Ga=d,d=i,i=21\033\\", "\033_Gi=21;OK\033\\");
        assertEnteringStringGivesResponse("\033_Ga=d,d=I,i=21\033\\", "\033_Gi=21;OK\033\\");
        assertEnteringStringGivesResponse("\033_Ga=d,d=i,i=21,q=2\033\\", "");

        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    public void testDeleteByIdWithoutImageIdRespondsError() {
        withTerminalSized(20, 4);
        // No response can be sent without an image id, so only check that nothing breaks.
        assertEnteringStringGivesResponse("\033_Ga=d,d=i\033\\", "");
        enterString("ok").assertLinesAre("ok                  ", "                    ",
            "                    ", "                    ");
    }

    public void testUnsupportedDeleteModeRespondsError() {
        withTerminalSized(20, 4);

        assertEnteringStringGivesResponse("\033_Ga=d,d=k,i=22\033\\",
            "\033_Gi=22;ENOTSUP:unsupported delete mode\033\\");
    }

    public void testDeleteByZIndex() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=61,q=2;" + RGB_BASE64_1X1 + "\033\\");
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=62,q=2;" + RGB_BASE64_1X1 + "\033\\");
        enterString("\033_Ga=p,i=61,p=1,U=1,c=2,r=2,z=-5,q=2\033\\");
        enterString("\033_Ga=p,i=62,p=1,U=1,c=2,r=2,z=5,q=2\033\\");
        assertNotNull(mTerminal.getKittyVirtualPlacement(61, 1));
        assertNotNull(mTerminal.getKittyVirtualPlacement(62, 1));

        // As per the protocol, only the `i`, `I`, `n`, `N`, `r` and `R` delete modes delete virtual
        // placements, so `d=Z` keeps them and the image data they reference.
        assertEnteringStringGivesResponse("\033_Ga=d,d=Z,z=-5,i=61\033\\", "\033_Gi=61;OK\033\\");
        assertNotNull(mTerminal.getKittyVirtualPlacement(61, 1));
        assertEquals(3, mTerminal.getKittyImageDataLength(61));
        assertNotNull(mTerminal.getKittyVirtualPlacement(62, 1));
        assertEquals(3, mTerminal.getKittyImageDataLength(62));
    }

    public void testFileAndTempFileTransmissionMediums() throws Exception {
        withTerminalSized(20, 4);
        java.io.File tempFile = java.io.File.createTempFile("tty-graphics-protocol-test-", ".bin");
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(tempFile)) {
            fos.write(new byte[] { 1, 2, 3, 4, 5, 6 });
        }
        String pathB64 = java.util.Base64.getEncoder().encodeToString(
            tempFile.getAbsolutePath().getBytes(java.nio.charset.StandardCharsets.UTF_8));

        // t=f with O=3,S=3 reads 3 bytes from offset 3 and keeps the file.
        assertEnteringStringGivesResponse("\033_Ga=t,f=24,s=1,v=1,t=f,O=3,S=3,i=71;" + pathB64 + "\033\\",
            "\033_Gi=71;OK\033\\");
        assertEquals(3, mTerminal.getKittyImageDataLength(71));
        assertTrue(tempFile.exists());

        // t=t deletes the file because its path contains tty-graphics-protocol.
        assertEnteringStringGivesResponse("\033_Ga=t,f=24,s=1,v=1,t=t,O=0,S=3,i=72;" + pathB64 + "\033\\",
            "\033_Gi=72;OK\033\\");
        assertEquals(3, mTerminal.getKittyImageDataLength(72));
        assertFalse(tempFile.exists());
    }

    public void testVirtualPlacementUnicodePlaceholder() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=81,q=2;" + RGB_BASE64_1X1 + "\033\\");
        enterString("\033[2;3H");
        assertCursorAt(1, 2);

        // U=1 virtual placement does not move cursor or write bitmap cells.
        assertEnteringStringGivesResponse("\033_Ga=p,i=81,p=3,U=1,c=4,r=2,z=-2,X=2,Y=3\033\\",
            "\033_Gi=81,p=3;OK\033\\");
        assertCursorAt(1, 2);
        TerminalEmulator.KittyVirtualPlacement vp = mTerminal.getKittyVirtualPlacement(81, 3);
        assertNotNull(vp);
        assertEquals(4, vp.mCols);
        assertEquals(2, vp.mRows);
        assertEquals(-2, vp.mZIndex);
        assertEquals(2, vp.mOffsetX);
        assertEquals(3, vp.mOffsetY);
    }

    public void testRelativePlacementMissingParentReturnsEnoparent() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=91,q=2;" + RGB_BASE64_1X1 + "\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=91,p=1,P=999,Q=1,H=1,V=1\033\\",
            "\033_Gi=91,p=1;ENOPARENT:parent placement not found\033\\");
    }

    public void testAnimationActions() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=101,q=2;" + RGB_BASE64_1X1 + "\033\\");
        assertEnteringStringGivesResponse("\033_Ga=a,i=101,s=3,v=1,r=1,z=50\033\\",
            "\033_Gi=101;OK\033\\");
        assertEnteringStringGivesResponse("\033_Ga=c,i=101,r=1,c=99\033\\",
            "\033_Gi=101;ENOENT:animation frame not found\033\\");
    }

    public void testZlibCompressionDecompressesRawAndPng() throws Exception {
        withTerminalSized(20, 4);

        byte[] rawRgb = new byte[] { 10, 20, 30, 40, 50, 60 };
        java.util.zip.Deflater deflater = new java.util.zip.Deflater();
        deflater.setInput(rawRgb);
        deflater.finish();
        byte[] buf = new byte[128];
        int len = deflater.deflate(buf);
        deflater.end();
        byte[] compressed = java.util.Arrays.copyOf(buf, len);
        String b64 = java.util.Base64.getEncoder().encodeToString(compressed);

        assertEnteringStringGivesResponse("\033_Ga=t,f=24,s=2,v=1,t=d,o=z,i=41;" + b64 + "\033\\",
            "\033_Gi=41;OK\033\\");
        assertEquals(6, mTerminal.getKittyImageDataLength(41));

        // Dimension mismatch after decompression returns EINVAL.
        assertEnteringStringGivesResponse("\033_Ga=t,f=24,s=3,v=1,t=d,o=z,i=42;" + b64 + "\033\\",
            "\033_Gi=42;EINVAL:image data of length 6 does not match the 9 bytes required for pixel dimensions 3x1\033\\");
    }

    public void testImageNumberAndDeleteByNumberAndRange() {
        withTerminalSized(20, 4);

        assertEnteringStringGivesResponse("\033_Ga=t,f=24,s=1,v=1,t=d,I=77;" + RGB_BASE64_1X1 + "\033\\",
            "\033_Gi=1,I=77;OK\033\\");
        assertEquals(3, mTerminal.getKittyImageDataLength(1));

        assertEnteringStringGivesResponse("\033_Ga=t,f=24,s=1,v=1,t=d,I=78;" + RGB_BASE64_1X1 + "\033\\",
            "\033_Gi=2,I=78;OK\033\\");
        assertEquals(3, mTerminal.getKittyImageDataLength(2));

        // Delete by image number (d=N) frees stored image data.
        assertEnteringStringGivesResponse("\033_Ga=d,d=N,I=77\033\\",
            "\033_Gi=1,I=77;OK\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(1));
        assertEquals(3, mTerminal.getKittyImageDataLength(2));

        // Delete by range (d=R) frees stored image data in [x, y].
        assertEnteringStringGivesResponse("\033_Ga=d,d=R,x=2,y=5,i=99\033\\",
            "\033_Gi=99;OK\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(2));
    }

    public void testDeleteByCursorCellColumnAndRow() {
        withTerminalSized(20, 4);

        assertEnteringStringGivesResponse("\033_Ga=d,d=c,i=50\033\\", "\033_Gi=50;OK\033\\");
        assertEnteringStringGivesResponse("\033_Ga=d,d=p,x=1,y=1,i=50\033\\", "\033_Gi=50;OK\033\\");
        assertEnteringStringGivesResponse("\033_Ga=d,d=x,x=1,i=50\033\\", "\033_Gi=50;OK\033\\");
        assertEnteringStringGivesResponse("\033_Ga=d,d=y,y=1,i=50\033\\", "\033_Gi=50;OK\033\\");
        assertEnteringStringGivesResponse("\033_Ga=d,d=p,x=0,y=1,i=50\033\\",
            "\033_Gi=50;EINVAL:invalid cell coordinates\033\\");
    }


    /** Create a kitty placement like {@link #addPlacement}, with a z-index and a parent placement. */
    private void addPlacement(int bitmapNum, long imageId, long placementId, int row, int column,
                              int zIndex, long parentImageId, long parentPlacementId) {
        addPlacement(bitmapNum, true, imageId, placementId, row, column, 1);
        mTerminal.getScreen().getTerminalBitmap(TextStyle.encodeTerminalBitmap(bitmapNum, 0, 0))
            .setKittyPlacementMeta(zIndex, 0, 0, parentImageId, parentPlacementId);
    }

    public void testDeleteByNumberActsOnTheNewestImageOnly() {
        withTerminalSized(20, 4);
        assertEnteringStringGivesResponse("\033_Ga=t,f=24,s=1,v=1,t=d,I=5;" + RGB_BASE64_1X1 + "\033\\",
            "\033_Gi=1,I=5;OK\033\\");
        assertEnteringStringGivesResponse("\033_Ga=t,f=24,s=1,v=1,t=d,I=5;" + RGB_BASE64_1X1 + "\033\\",
            "\033_Gi=2,I=5;OK\033\\");

        assertEnteringStringGivesResponse("\033_Ga=d,d=N,I=5\033\\", "\033_Gi=2,I=5;OK\033\\");
        assertEquals(3, mTerminal.getKittyImageDataLength(1));
        assertEquals(-1, mTerminal.getKittyImageDataLength(2));

        // The older image is the newest one with the number now.
        assertEnteringStringGivesResponse("\033_Ga=d,d=N,I=5\033\\", "\033_Gi=1,I=5;OK\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(1));
    }

    public void testUppercaseDeleteKeepsImageDataThatIsStillReferenced() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=70,q=2;" + RGB_BASE64_1X1 + "\033\\");
        enterString("\033_Ga=p,i=70,p=1,U=1,c=1,r=1,q=2\033\\");
        enterString("\033_Ga=p,i=70,p=2,U=1,c=1,r=1,q=2\033\\");

        // The second virtual placement still references the image.
        assertEnteringStringGivesResponse("\033_Ga=d,d=I,i=70,p=1\033\\", "\033_Gi=70,p=1;OK\033\\");
        assertNull(mTerminal.getKittyVirtualPlacement(70, 1));
        assertEquals(3, mTerminal.getKittyImageDataLength(70));

        assertEnteringStringGivesResponse("\033_Ga=d,d=I,i=70,p=2\033\\", "\033_Gi=70,p=2;OK\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(70));

        // A placement in the cells keeps the data of its image from being freed by `d=C` too, if the
        // image has another placement that was not deleted.
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=71,q=2;" + RGB_BASE64_1X1 + "\033\\");
        addPlacement(0, 71, 1, 0, 0, 0, KittyImage.IMAGE_ID__NONE, KittyImage.PLACEMENT_ID__NONE);
        addPlacement(1, 71, 2, 2, 5, 0, KittyImage.IMAGE_ID__NONE, KittyImage.PLACEMENT_ID__NONE);
        enterString("\033[1;1H");
        assertEnteringStringGivesResponse("\033_Ga=d,d=C,i=71\033\\", "\033_Gi=71;OK\033\\");
        assertFalse(hasBitmap(0));
        assertTrue(hasBitmap(1));
        assertEquals(3, mTerminal.getKittyImageDataLength(71));
    }

    public void testDeleteByCellAndZIndex() {
        withTerminalSized(20, 4);
        addPlacement(0, 81, 1, 1, 2, 4, KittyImage.IMAGE_ID__NONE, KittyImage.PLACEMENT_ID__NONE);
        // A placement that intersects the cell is only deleted if it has the z-index.
        assertEnteringStringGivesResponse("\033_Ga=d,d=q,x=3,y=2,z=-3,i=81\033\\", "\033_Gi=81;OK\033\\");
        assertTrue(hasBitmap(0));
        assertEnteringStringGivesResponse("\033_Ga=d,d=q,x=3,y=2,z=4,i=81\033\\", "\033_Gi=81;OK\033\\");
        assertFalse(hasBitmap(0));
        assertEnteringStringGivesResponse("\033_Ga=d,d=q,x=0,y=2,z=4,i=81\033\\",
            "\033_Gi=81;EINVAL:invalid cell coordinates\033\\");
    }

    public void testDeleteFrameOfImageWithSingleFrame() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=120,q=2;" + RGB_BASE64_1X1 + "\033\\");
        // An image keeps its only frame, `d=F` frees it once nothing references it.
        assertEnteringStringGivesResponse("\033_Ga=d,d=f,i=120\033\\", "\033_Gi=120;OK\033\\");
        assertEquals(3, mTerminal.getKittyImageDataLength(120));
        assertEnteringStringGivesResponse("\033_Ga=d,d=F,i=120\033\\", "\033_Gi=120;OK\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(120));
        assertEnteringStringGivesResponse("\033_Ga=d,d=f,i=120\033\\",
            "\033_Gi=120;ENOENT:no image transmitted for image id\033\\");
    }

    public void testVirtualPlacementCannotBeRelative() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=92,q=2;" + RGB_BASE64_1X1 + "\033\\");
        assertEnteringStringGivesResponse("\033_Ga=p,i=92,p=2,U=1,P=92,Q=1\033\\",
            "\033_Gi=92,p=2;EINVAL:virtual placement cannot be a relative placement\033\\");
        assertNull(mTerminal.getKittyVirtualPlacement(92, 2));
    }

    public void testRelativePlacementCycleAndDepth() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=95,q=2;" + RGB_BASE64_1X1 + "\033\\");
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=96,q=2;" + RGB_BASE64_1X1 + "\033\\");

        // A placement cannot be its own parent.
        assertEnteringStringGivesResponse("\033_Ga=p,i=95,p=1,P=95,Q=1\033\\",
            "\033_Gi=95,p=1;ECYCLE:relative placement would form a cycle\033\\");

        // Placement 95:1 is a child of 96:1, which therefore cannot become a child of 95:1.
        addPlacement(0, 96, 1, 0, 0, 0, KittyImage.IMAGE_ID__NONE, KittyImage.PLACEMENT_ID__NONE);
        addPlacement(1, 95, 1, 0, 2, 0, 96, 1);
        assertEnteringStringGivesResponse("\033_Ga=p,i=96,p=1,P=95,Q=1\033\\",
            "\033_Gi=96,p=1;ECYCLE:relative placement would form a cycle\033\\");

        // A chain of 17 parents is longer than the 16 that are supported.
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=95,q=2;" + RGB_BASE64_1X1 + "\033\\");
        addPlacement(0, 97, 1, 0, 0, 0, KittyImage.IMAGE_ID__NONE, KittyImage.PLACEMENT_ID__NONE);
        for (int i = 2; i <= 17; i++) {
            addPlacement(i - 1, 97, i, 0, i - 1, 0, 97, i - 1);
        }
        assertEnteringStringGivesResponse("\033_Ga=p,i=95,p=1,P=97,Q=17\033\\",
            "\033_Gi=95,p=1;ETOODEEP:too many parents of relative placement\033\\");
        // A chain of 16 is fine, the placement only fails as bitmaps cannot be created in unit tests.
        assertEnteringStringGivesResponse("\033_Ga=p,i=95,p=1,P=97,Q=16\033\\",
            "\033_Gi=95,p=1;EBADPNG:displaying image failed\033\\");
    }

    public void testRelativePlacementOfVirtualPlacement() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=93,q=2;" + RGB_BASE64_1X1 + "\033\\");
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=94,q=2;" + RGB_BASE64_1X1 + "\033\\");
        enterString("\033_Ga=p,i=93,p=4,U=1,c=2,r=1,q=2\033\\");

        // A placement relative to a virtual placement is positioned by its placeholders whenever
        // the screen is drawn, so it needs none on the screen yet, and no bitmap of its own.
        assertEnteringStringGivesResponse("\033_Ga=p,i=94,p=1,P=93,Q=4,H=1,V=1\033\\",
            "\033_Gi=94,p=1;OK\033\\");
        assertEquals(1, mTerminal.getKittyFloatingPlacements().size());
        assertEquals(3, mTerminal.getKittyImageDataLength(94));

        // Placeholder cells of image 93 (256-color foreground) and placement 4 (underline color).
        String placeholder = new String(Character.toChars(KittyPlaceholder.CODE_POINT));
        String row0 = new String(Character.toChars(KittyPlaceholder.DIACRITICS[0]));
        String col1 = new String(Character.toChars(KittyPlaceholder.DIACRITICS[1]));
        enterString("\033[2;4H\033[38;5;93;58;5;4m" + placeholder + row0 + placeholder + row0 + col1 + "\033[0m");
        assertArrayEquals(new int[] {1, 3}, mTerminal.getScreen().findKittyPlaceholderOrigin(93, 4));
        assertNull(mTerminal.getScreen().findKittyPlaceholderOrigin(93, 5));
        assertArrayEquals(new int[] {2, 4}, mTerminal.resolveKittyFloatingOrigin(
            mTerminal.getKittyFloatingPlacements().get(0), mTerminal.getScreen()::findKittyPlaceholderOrigin));

        // Placing it again replaces it, and a placement relative to an unknown one has no parent.
        enterString("\033_Ga=p,i=94,p=1,P=93,Q=4,H=2,q=2\033\\");
        assertEquals(1, mTerminal.getKittyFloatingPlacements().size());
        assertEnteringStringGivesResponse("\033_Ga=p,i=94,p=2,P=93,Q=9\033\\",
            "\033_Gi=94,p=2;ENOPARENT:parent placement not found\033\\");

        // Deleting the image of the virtual parent deletes the relative placement too.
        assertEnteringStringGivesResponse("\033_Ga=d,d=I,i=93\033\\", "\033_Gi=93;OK\033\\");
        assertEquals(0, mTerminal.getKittyFloatingPlacements().size());
        assertEquals(-1, mTerminal.getKittyImageDataLength(93));
        assertEquals(3, mTerminal.getKittyImageDataLength(94));
    }

    public void testFrameChunksRepeatTheFrameAction() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=130,q=2;" + RGB_BASE64_1X1 + "\033\\");
        // The continuation chunks of `a=f` pass `a=f` again, which must continue the frame instead
        // of starting a new command without an image id, which would get no response at all.
        assertEnteringStringGivesResponse("\033_Ga=f,i=130,f=24,s=2,v=2,m=1;" +
            RGB_BASE64_2X2.substring(0, 8) + "\033\\", "");
        assertEnteringStringGivesResponse("\033_Ga=f,m=0;" + RGB_BASE64_2X2.substring(8) + "\033\\",
            "\033_Gi=130;EBADPNG:invalid frame image data\033\\");
    }

    public void testRgbaToArgb() {
        assertEquals(0xffff0000, TerminalEmulator.rgbaToArgb(4278190335L));
        assertEquals(0x8800ff00, TerminalEmulator.rgbaToArgb(0x00ff0088L));
        assertEquals(0, TerminalEmulator.rgbaToArgb(0));
    }

    public void testResetClearsVirtualPlacements() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=24,s=1,v=1,t=d,i=140,q=2;" + RGB_BASE64_1X1 + "\033\\");
        enterString("\033_Ga=p,i=140,p=1,U=1,q=2\033\\");
        assertNotNull(mTerminal.getKittyVirtualPlacement(140, 1));
        enterString("\033c");
        assertNull(mTerminal.getKittyVirtualPlacement(140, 1));
        assertEquals(-1, mTerminal.getKittyImageDataLength(140));
    }

    /* The command sequences of actual clients. */

    public void testHerdrCommandSequence() {
        // The exact sequences the herdr client sends, which transmits an image once and then
        // displays it again for every frame with an `a=p` command. Every command passes `q=2`, so the
        // terminal must stay completely silent, and the cursor is positioned with `CUP` before every
        // placement, which `C=1` requires to be left alone.
        withTerminalSized(20, 6);

        // Transmit, in two chunks like herdr does for image data larger than one chunk.
        enterString("\033_Ga=t,t=d,f=100,s=1,v=1,i=424242,q=2,m=1;" + PNG_BASE64_CHUNK_0 + "\033\\");
        enterString("\033_Gm=0,q=2;" + PNG_BASE64_CHUNK_1 + "\033\\");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(424242));

        // Place, for two consecutive frames without transmitting the image again.
        enterString("\033[2;1H");
        enterString("\033_Ga=p,i=424242,p=1,c=20,r=4,z=0,C=1,q=2\033\\");
        assertCursorAt(1, 0);
        enterString("\033_Ga=d,d=i,i=424242,p=1,q=2;\033\\");
        enterString("\033[2;1H");
        // The optional keys herdr only adds when the corresponding fields are non zero. The source
        // rectangle covers the entire `1x1` image that was transmitted with `s=1,v=1` above.
        enterString("\033_Ga=p,i=424242,p=1,c=20,r=4,z=0,C=1,q=2,x=0,y=0,w=1,h=1,X=0,Y=0\033\\");
        assertCursorAt(1, 0);

        // The image data is kept for every frame until it is explicitly freed.
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(424242));
        enterString("\033_Ga=d,d=I,i=424242,q=2;\033\\");
        assertEquals(-1, mTerminal.getKittyImageDataLength(424242));

        assertEquals("", mOutput.getOutputAndClear());
        assertLinesAre("                    ", "                    ", "                    ",
            "                    ", "                    ", "                    ");
    }

    public void testYaziCapabilityQueryAndRawTransmitSequence() {
        // Yazi probes with a capability query followed by `CSI c` (Primary Device Attributes), and
        // expects the graphics response before the device attributes response if the protocol is
        // supported. It transmits raw `RGB`/`RGBA` pixel data and never `PNG`.
        withTerminalSized(20, 6);
        assertEnteringStringGivesResponse("\033_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA\033\\\033[c",
            "\033_Gi=31;OK\033\\" + "\033[?64;1;2;4;6;9;15;18;21;22c");

        assertEnteringStringGivesResponse(
            "\033_Ga=T,f=32,t=d,i=31,s=2,v=2,c=2,r=1,m=0,q=1;" + RGBA_BASE64_2X2 + "\033\\",
            // Creating the bitmap always fails in unit tests, and `q=1` does not suppress errors.
            "\033_Gi=31;EBADPNG:displaying image failed\033\\");
        assertEquals(16, mTerminal.getKittyImageDataLength(31));
    }


    /* Regressions for other APC commands. */

    public void testNonKittyApcCommandsAreStillIgnoredSilently() {
        // Only `APC` commands starting with `G` are kitty graphics commands.
        withTerminalSized(12, 2);
        assertEnteringStringGivesResponse("hello \033_some\023\033_\\apc#end\033\\ world", "");
        assertLinesAre("hello  world", "            ");

        withTerminalSized(12, 2);
        assertEnteringStringGivesResponse("\033_Ha=T,f=100,t=d,i=1,m=0;" + PNG_BASE64 + "\033\\", "");
        assertLinesAre("            ", "            ");

        withTerminalSized(12, 2);
        assertEnteringStringGivesResponse("\033_\033\\", "");
        assertLinesAre("            ", "            ");
    }

    public void testOldestKittyImageDataIsEvictedWhenTooManyImagesAreTransmitted() {
        withTerminalSized(20, 4);

        // At most 512 images are stored, so transmitting 513 images must evict the oldest one.
        for (int imageId = 1; imageId <= 513; imageId++) {
            enterString("\033_Ga=t,f=100,t=d,i=" + imageId + ",m=0,q=2;" + PNG_BASE64 + "\033\\");
        }

        assertEquals(-1, mTerminal.getKittyImageDataLength(1));
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(2));
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(513));
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(2));
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(33));

        // Re-transmitting an image does not evict any other image.
        enterString("\033_Ga=t,f=100,t=d,i=33,m=0,q=2;" + PNG_BASE64 + "\033\\");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(2));
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(33));
    }

    public void testKittyImageDataIsFreedOnTerminalReset() {
        withTerminalSized(20, 4);
        enterString("\033_Ga=t,f=100,t=d,i=23,m=0,q=2;" + PNG_BASE64 + "\033\\");
        assertEquals(PNG_LENGTH, mTerminal.getKittyImageDataLength(23));

        // `ESC c` - full reset (RIS).
        enterString("\033c");
        assertEquals(-1, mTerminal.getKittyImageDataLength(23));
    }

}
