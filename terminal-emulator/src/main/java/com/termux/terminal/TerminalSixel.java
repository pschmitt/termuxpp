package com.termux.terminal;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.PorterDuff;

/**
 * A terminal sixel received via `DCS q s..s ST` or `DCS P1; P2; P3; q s..s ST`.
 *
 * **See Also:**
 * - `TerminalEmulator.ESC_DCS__SIXEL`
 * - https://vt100.net/docs/vt3xx-gp/chapter14.html
 * - https://en.wikipedia.org/wiki/Sixel
 * - https://www.digiater.nl/openvms/decus/vax90b1/krypton-nasa/all-about-sixels.text
 */
public class TerminalSixel {

    public static final String LOG_TAG = "TerminalSixel";



    public static final int[] SIXEL__INITIAL_COLOR_MAP = {
        0xFF000000, 0xFF3333CC, 0xFFCC2323, 0xFF33CC33, 0xFFCC33CC, 0xFF33CCCC, 0xFFCCCC33, 0xFF777777,
        0xFF444444, 0xFF565699, 0xFF994444, 0xFF569956, 0xFF995699, 0xFF569999, 0xFF999956, 0xFFCCCCCC
    };

    /**
     * A sixel is a group of six pixels in a vertical column.
     */
    public static final int SIXEL__LINE_LEN = 6;

    /** Maximum number of addressable Sixel color registers. */
    public static final int SIXEL__COLOR_MAP_SIZE = 256;

    /**
     * The amount of extra dimension added when resizing a sixel when receiving more image data.
     */
    public static final int SIXEL__BITMAP_RESIZE_EXTRA_DIMENSION = 100;

    /**
     * The max value for the sixel Graphics Repeat Introducer.
     *
     * The value `8192` can support 8K images, see also {@link TerminalBitmap#MAX_BITMAP_SIZE}.
     *
     * Each repeat creates a new sixel line of `1x6` pixels, where `6` is the {@link #SIXEL__LINE_LEN}.
     *
     *  - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.3.1
     */
    public static final int SIXEL__MAX_REPEAT = 8192;

    /** The max width and height a sixel image is grown to for its background and aspect ratio. */
    public static final int SIXEL__MAX_DIMENSION = 8192;



    protected final TerminalSessionClient mClient;

    protected Bitmap mBitmap;

    protected int mWidth;
    protected int mHeight;

    protected int mCurX;
    protected int mCurY;

    protected final int[] mColorMap;
    protected int mColor;

    /**
     * Whether the pixels the image does not set stay transparent (`P2=1` of the `DCS P1;P2;P3 q`
     * introducer), instead of taking the color of color register `0` (`P2=0` or `2`, the default).
     */
    protected boolean mTransparentBackground = true;

    /** The width and height passed with the `Raster Attributes` command, or `0`. */
    protected int mRasterWidth;
    protected int mRasterHeight;

    /** The pixel aspect ratio `Pan;Pad` passed with the `Raster Attributes` command, `1:1` by default. */
    protected int mAspectNumerator = 1;
    protected int mAspectDenominator = 1;



    protected TerminalSixel(TerminalSessionClient client, Bitmap bitmap, int[] colorMap) {
        mClient = client;

        mBitmap = bitmap;

        mWidth = 0;
        mHeight = 0;

        mCurX = 0;
        mCurY = 0;

        // The image uses the color map it is given, so that its color definitions are kept in it
        // for the next image if the color registers are shared, or its own private color map.
        mColorMap = colorMap != null ? colorMap : newColorMap();
        mColor = mColorMap[0];
    }

    /** Get a color map with the initial colors of the VT340. */
    public static int[] newColorMap() {
        int[] colorMap = new int[SIXEL__COLOR_MAP_SIZE];
        resetColorMap(colorMap);
        return colorMap;
    }

    /** Reset a color map to the initial colors of the VT340. */
    public static void resetColorMap(int[] colorMap) {
        java.util.Arrays.fill(colorMap, 0xFF000000);
        System.arraycopy(SIXEL__INITIAL_COLOR_MAP, 0, colorMap, 0, SIXEL__INITIAL_COLOR_MAP.length);
    }



    public static TerminalSixel build(TerminalSessionClient client, int bitmapWidth, int bitmapHeight) {
        return build(client, bitmapWidth, bitmapHeight, null);
    }

    /**
     * Build a sixel that draws into a bitmap of the initial size.
     *
     * @param colorMap The color map of the image, which the image changes if it defines colors, or
     *                 `null` for a new private one.
     */
    public static TerminalSixel build(TerminalSessionClient client, int bitmapWidth, int bitmapHeight, int[] colorMap) {
        try {

            Bitmap bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(0);

            return new TerminalSixel(client, bitmap, colorMap);
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            Logger.logError(client, LOG_TAG, "Create sixel bitmap for" +
                " width " + bitmapWidth + " with height " + bitmapHeight + " failed: " + t.getMessage());
            return null;
        }
    }



    public TerminalSessionClient getClient() {
        return mClient;
    }


    public Bitmap getBitmap() {
        return mBitmap;
    }


    public int getWidth() {
        return mWidth;
    }

    public int getHeight() {
        return mHeight;
    }


    public int getCurX() {
        return mCurX;
    }

    public int getCurY() {
        return mCurY;
    }


    public int[] getColorMap() {
        return mColorMap;
    }

    public int getColor() {
        return mColor;
    }



    public boolean readData(int codePoint, int repeat) {
        if (mBitmap == null) {
            return false;
        }

        if (repeat > TerminalSixel.SIXEL__MAX_REPEAT) {
            Logger.logError(mClient, LOG_TAG, "The sixel repeat value " + repeat + " is greater than max repeat value " + TerminalSixel.SIXEL__MAX_REPEAT);
            return false;
        }

        // Graphics Carriage Return `$`.
        // > The $ (2/4) character indicates the end of the sixel line. The active position returns
        // > to the left page border of the same sixel line. You can use this character to overprint lines.
        // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.3.4
        if (codePoint == '$') {
            mCurX = 0;
            return true;
        }

        // Graphics New Line `-`.
        // > The - (2/13) character indicates the end of a sixel line. The active position moves to
        // > the left margin of the next sixel line.
        // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.3.5
        if (codePoint == '-') {
            mCurX = 0;
            mCurY += SIXEL__LINE_LEN;
            return true;
        }

        if (mBitmap.getWidth() < mCurX + repeat) {
            int newBitmapWidth = mCurX + repeat + SIXEL__BITMAP_RESIZE_EXTRA_DIMENSION;

            if (newBitmapWidth < 0) {
                Logger.logError(mClient, LOG_TAG, "The new sixel bitmap width overflowed: " +
                    mCurX + " (cursor x) + " + repeat + " (repeat) + " + SIXEL__BITMAP_RESIZE_EXTRA_DIMENSION);
                return false;
            }

            mBitmap = TerminalBitmap.resizeBitmap(LOG_TAG, "sixel", mClient, mBitmap, newBitmapWidth, mBitmap.getHeight());
            if (mBitmap == null) {
                return false;
            }
        }

        if (mBitmap.getHeight() < mCurY + SIXEL__LINE_LEN) {
            // Very unlikely to resize both at the same time.
            int newBitmapHeight = mCurY + SIXEL__BITMAP_RESIZE_EXTRA_DIMENSION;

            if (newBitmapHeight < 0) {
                Logger.logError(mClient, LOG_TAG, "The new sixel bitmap height overflowed: " +
                    mCurY + " (cursor y) + " + SIXEL__BITMAP_RESIZE_EXTRA_DIMENSION);
                return false;
            }

            mBitmap = TerminalBitmap.resizeBitmap(LOG_TAG, "sixel", mClient, mBitmap, mBitmap.getWidth(), newBitmapHeight);
            if (mBitmap == null) {
                return false;
            }
        }

        if (mCurX + repeat > mBitmap.getWidth()) {
            repeat = mBitmap.getWidth() - mCurX;
        }

        if (mCurY + SIXEL__LINE_LEN > mBitmap.getHeight()) {
            Logger.logError(mClient, LOG_TAG, "The sixel curson y position " +
                mCurY + SIXEL__LINE_LEN + " is greater than bitmap height " + mBitmap.getHeight());
            return false;
        }

        // Sixel data characters are in the range of `?` (0x3F) to `~` (0x7E).
        // > Each sixel data character represents six vertical pixels of data. Each sixel data character
        // > represents a binary value equal to the character code value minus hex 3F.
        // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.2.1
        if (repeat > 0 && codePoint >= '?' && codePoint <= '~') {
            int b = codePoint - '?';
            if (mCurY + SIXEL__LINE_LEN > mHeight) {
                mHeight = mCurY + SIXEL__LINE_LEN;
            }

            while (repeat-- > 0) {
                for (int i = 0; i < SIXEL__LINE_LEN; i++) {
                    if ((b & (1 << i)) != 0) {
                        mBitmap.setPixel(mCurX, mCurY + i, mColor);
                    }
                }

                mCurX += 1;
                if (mCurX > mWidth) {
                    mWidth = mCurX;
                }
            }
        }

        return true;
    }

    public boolean resize(int sixelWidth, int sixelHeight) {
        if (mBitmap == null) {
            return false;
        }

        if (sixelWidth < 1 || sixelHeight < 1)
            return false;

        int bitmapWidth = mBitmap.getWidth();
        int newBitmapWidth = Math.max(sixelWidth, bitmapWidth);

        int bitmapHeight = mBitmap.getHeight();
        int newBitmapHeight = Math.max(sixelHeight, bitmapHeight);

        if (bitmapWidth < newBitmapWidth || bitmapHeight < newBitmapHeight) {
            mBitmap = TerminalBitmap.resizeBitmap(LOG_TAG, "sixel", mClient, mBitmap, newBitmapWidth, newBitmapHeight);
            return mBitmap != null;
        }

        return true;
    }

    public void setColor(int color) {
        if (color >= 0 && color < mColorMap.length) {
            mColor = mColorMap[color];
        }
    }

    public void setRGBColor(int color, int r, int g, int b) {
        if (color >= 0 && color < mColorMap.length) {
            int red = Math.min(255, r * 255/100);
            int green = Math.min(255, g * 255/100);
            int blue = Math.min(255, b * 255/100);
            mColor = 0xff000000 + (red << 16) + (green << 8) + blue;
            mColorMap[color] = mColor;
        }
    }

    /**
     * Define a color register with the HLS color system of `# Pc; 1; Ph; Pl; Ps`, where the hue is
     * `0`-`360` degrees and the lightness and saturation are `0`-`100` percent.
     */
    public void setHLSColor(int color, int h, int l, int s) {
        if (color >= 0 && color < mColorMap.length) {
            mColor = hlsToArgb(h, l, s);
            mColorMap[color] = mColor;
        }
    }

    /**
     * Convert an HLS color of the sixel protocol to an ARGB color. Unlike the usual HSL, the hue
     * angle of DEC terminals starts at blue: `0` is blue, `120` red and `240` green.
     *
     * - https://vt100.net/docs/vt3xx-gp/chapter2.html#S2.4
     */
    public static int hlsToArgb(int h, int l, int s) {
        float hue = (((h + 240) % 360) + 360) % 360 / 60f;
        float lightness = Math.max(0, Math.min(100, l)) / 100f;
        float saturation = Math.max(0, Math.min(100, s)) / 100f;
        float chroma = (1 - Math.abs(2 * lightness - 1)) * saturation;
        float x = chroma * (1 - Math.abs(hue % 2 - 1));
        float r = 0, g = 0, b = 0;
        switch ((int) hue) {
            case 0: r = chroma; g = x; break;
            case 1: r = x; g = chroma; break;
            case 2: g = chroma; b = x; break;
            case 3: g = x; b = chroma; break;
            case 4: r = x; b = chroma; break;
            default: r = chroma; b = x; break;
        }
        float m = lightness - chroma / 2;
        return 0xff000000 | (Math.round((r + m) * 255) << 16) | (Math.round((g + m) * 255) << 8) | Math.round((b + m) * 255);
    }

    /** Set the background select `P2` of the `DCS P1;P2;P3 q` introducer. */
    public void setBackgroundSelect(int backgroundSelect) {
        mTransparentBackground = backgroundSelect == 1;
    }

    /** Set the pixel aspect ratio and size of the image from a `" Pan; Pad; Ph; Pv` command. */
    public void setRasterAttributes(int aspectNumerator, int aspectDenominator, int width, int height) {
        if (aspectNumerator > 0 && aspectDenominator > 0) {
            mAspectNumerator = aspectNumerator;
            mAspectDenominator = aspectDenominator;
        }
        mRasterWidth = Math.max(0, width);
        mRasterHeight = Math.max(0, height);
    }

    /**
     * Finish the image once all its data has been read: fill the pixels it did not set with the
     * color of color register `0` unless its background is transparent, and stretch it for a
     * pixel aspect ratio other than `1:1`.
     *
     * An image with an opaque background covers at least the size passed with the `Raster
     * Attributes` command, as on a VT340.
     *
     * @return Returns `false` if the image could not be finished.
     */
    public boolean finish() {
        if (mBitmap == null) return false;

        if (!mTransparentBackground) {
            int width = Math.max(mWidth, Math.min(mRasterWidth, SIXEL__MAX_DIMENSION));
            int height = Math.max(mHeight, Math.min(mRasterHeight, SIXEL__MAX_DIMENSION));
            if (width < 1 || height < 1) return true;
            if (!fitsMaxBitmapSize(width, height)) return false;
            if (width > mBitmap.getWidth() || height > mBitmap.getHeight()) {
                if (!resize(width, height)) return false;
            }
            mWidth = width;
            mHeight = height;
            Bitmap image = Bitmap.createBitmap(mBitmap, 0, 0, width, height).copy(Bitmap.Config.ARGB_8888, true);
            new Canvas(image).drawColor(mColorMap[0], PorterDuff.Mode.DST_OVER);
            mBitmap = image;
        }

        // The ratio is rounded to whole pixels, since a pixel of the image is drawn as a block of
        // pixels on the screen.
        int scaleY = Math.max(1, Math.round((float) mAspectNumerator / mAspectDenominator));
        int scaleX = Math.max(1, Math.round((float) mAspectDenominator / mAspectNumerator));
        if ((scaleX > 1 || scaleY > 1) && mWidth > 0 && mHeight > 0) {
            int width = (int) Math.min((long) mWidth * scaleX, SIXEL__MAX_DIMENSION);
            int height = (int) Math.min((long) mHeight * scaleY, SIXEL__MAX_DIMENSION);
            if (!fitsMaxBitmapSize(width, height)) return false;
            Bitmap image = Bitmap.createBitmap(mBitmap, 0, 0, mWidth, mHeight);
            mBitmap = Bitmap.createScaledBitmap(image, width, height, false);
            mWidth = width;
            mHeight = height;
        }
        return mBitmap != null;
    }

    /** Whether an `ARGB_8888` bitmap of the size stays within {@link TerminalBitmap#MAX_BITMAP_SIZE}. */
    private boolean fitsMaxBitmapSize(int width, int height) {
        if ((long) width * height * 4 <= TerminalBitmap.MAX_BITMAP_SIZE) return true;
        Logger.logError(mClient, LOG_TAG, "The sixel image size " + width + "x" + height + " is too large");
        return false;
    }

}
