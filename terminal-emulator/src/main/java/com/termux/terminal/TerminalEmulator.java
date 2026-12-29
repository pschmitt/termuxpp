package com.termux.terminal;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Stack;

/**
 * Renders text into a screen. Contains all the terminal-specific knowledge and state. Emulates a subset of the X Window
 * System xterm terminal, which in turn is an emulator for a subset of the Digital Equipment Corporation vt100 terminal.
 * <p>
 * See also 7-bit Code Table defined at https://vt100.net/docs/vt220-rm/chapter2.html#S2.3.1
 * <p>
 * References:
 * <ul>
 * <li>http://invisible-island.net/xterm/ctlseqs/ctlseqs.html</li>
 * <li>http://en.wikipedia.org/wiki/ANSI_escape_code</li>
 * <li>http://man.he.net/man4/console_codes</li>
 * <li>http://bazaar.launchpad.net/~leonerd/libvterm/trunk/view/head:/src/state.c</li>
 * <li>http://www.columbia.edu/~kermit/k95manual/iso2022.html</li>
 * <li>http://www.vt100.net/docs/vt510-rm/chapter4</li>
 * <li>http://en.wikipedia.org/wiki/ISO/IEC_2022 - for 7-bit and 8-bit GL GR explanation</li>
 * <li>http://bjh21.me.uk/all-escapes/all-escapes.txt - extensive!</li>
 * <li>http://woldlab.caltech.edu/~diane/kde4.10/workingdir/kubuntu/konsole/doc/developer/old-documents/VT100/techref.
 * html - document for konsole - accessible!</li>
 * </ul>
 */
public final class TerminalEmulator {

    /** Log unknown or unimplemented escape sequences received from the shell process. */
    private static final boolean LOG_ESCAPE_SEQUENCES = false;

    public static final int MOUSE_LEFT_BUTTON = 0;

    /** Mouse moving while having left mouse button pressed. */
    public static final int MOUSE_LEFT_BUTTON_MOVED = 32;
    public static final int MOUSE_WHEELUP_BUTTON = 64;
    public static final int MOUSE_WHEELDOWN_BUTTON = 65;

    /** Used for invalid data - http://en.wikipedia.org/wiki/Replacement_character#Replacement_character */
    public static final int UNICODE_REPLACEMENT_CHAR = 0xFFFD;

    /*
     * Escape sequences starting with an ESC character.
     *
     * - https://vt100.net/docs/vt220-rm/chapter2.html#S2.5.1
     * - https://invisible-island.net/xterm/ctlseqs/ctlseqs.html#h3-Controls-beginning-with-ESC
     * - https://invisible-island.net/xterm/ctlseqs/ctlseqs.html#h3-C1-lparen-8-Bit-rparen-Control-Characters
     * - https://en.wikipedia.org/wiki/C0_and_C1_control_codes
     */

    /** Escape processing: Not currently in an escape sequence. */
    private static final int ESC_NONE = 0;
    /** Escape processing: Have seen an ESC character - proceed to {@link #doEsc(int)} */
    private static final int ESC = 1;
    /** Escape processing: Have seen ESC POUND */
    private static final int ESC_POUND = 2;
    /** Escape processing: Have seen ESC and a character-set-select ( char */
    private static final int ESC_SELECT_LEFT_PAREN = 3;
    /** Escape processing: Have seen ESC and a character-set-select ) char */
    private static final int ESC_SELECT_RIGHT_PAREN = 4;
    /** Escape processing: "ESC [" or CSI (Control Sequence Introducer). */
    private static final int ESC_CSI = 6;
    /** Escape processing: ESC [ ? */
    private static final int ESC_CSI_QUESTIONMARK = 7;
    /** Escape processing: ESC [ $ */
    private static final int ESC_CSI_DOLLAR = 8;
    /** Escape processing: ESC % */
    private static final int ESC_PERCENT = 9;
    /**
     * Escape processing: `ESC ]` for Operating System Command (OSC)
     * <p>
     * `OSC` commands may be in one of the following formats:
     * - `OSC Ps ; Pt BEL` where `BEL` is the bell control passed as `\a`.
     * - `OSC Ps ; Pt ST` where `ST` is the string terminator passed as `ESC \`.
     * `ST` is the preferred standard for modern terminals.
     * <p>
     * If an `OSC` escape sequence is received, then {@link #mEscapeState} is set to {@link #ESC_OSC}
     * and {@link #receiveOsc(int)} is called by {@link #processCodePoint(int)}.
     * - By default it will add bytes received after `OSC` escape sequence to {@link #mTerminalControlArgs}.
     * - If a `BEL` is received, then {@link #doOsc(String)} is called to process
     *   the OSC command.
     * - If an `ESC` is received, then {@link #mEscapeState} is set to {@link #ESC_OSC__ESC} and
     *   {@link #receiveOscEsc(int)} is called for the next code point.
     *   - If the next code point is a `\` for `ST`, then {@link #doOsc(String)} is
     *     called to process the OSC command.
     *   - If the next code point is not a `\`, then {@link #mEscapeState} is set back to
     *     {@link #ESC_OSC} as `ESC` may be part of command data as so it is added to
     *     {@link #mTerminalControlArgs}, and for later code points {@link #receiveOsc(int)} is called
     *     instead.
     * <p>
     * While an `OSC` is being received, {@link #mOscType} may be set to the command type when it
     * has been fully received by {@link #setOscTypeVariables()}.
     * <p>
     * See also {@link #mIsFastPathOsc} for enabling fast path for specific `OSC` commands if required
     * via {@link #setOscTypeVariables()}.
     * <p>
     * See also {@link #mIgnoreCrLfForOsc} to prevent printing of CR/LF characters for specific
     * `OSC` commands if required via {@link #setOscTypeVariables()}.
     * <p>
     * - https://invisible-island.net/xterm/ctlseqs/ctlseqs.html#h3-Operating-System-Commands
     */
    private static final int ESC_OSC = 10;
    /** Escape processing: `ESC` received while receiving a {@link #ESC_OSC} command.  */
    private static final int ESC_OSC__ESC = 11;
    /** Escape processing: ESC [ > */
    private static final int ESC_CSI_BIGGERTHAN = 12;
    /**
     * Escape procession: `ESC P` for Device Control String (DCS)
     * <p>
     * `DCS` commands are in the format `DCS data ST` where `ST` is the string terminator passed as `ESC \`.
     * `data` is application defined raw data without any specific standards.
     * <p>
     * If an `DCS` escape sequence is received, then {@link #mEscapeState} is set to {@link #ESC_DCS}
     * and {@link #doDcs(int)} is called by {@link #processCodePoint(int)}.
     * - By default it will add bytes received after `DCS` escape sequence to {@link #mTerminalControlArgs}.
     * - If an `ESC` is received by {@link #processCodePoint(int)}, then {@link #ESC_DCS__ESC} set
     *   to `true`.
     * - If the next code point is a `\` for `ST`, then {@link #doDcs(int)} processes the DCS command.
     * - If the next code point is not a `\`, then {@link #ESC_DCS__ESC} is set back to `false` as
     *   `ESC` may be part of command data as so it is added to {@link #mTerminalControlArgs}.
     *  - For certain commands like sixel commands, {@link #doDcs(int)} alters the default behaviour.
     * <p>
     * See also {@link #mIsFastPathDcs} for enabling fast path for specific `DCS` commands if required.
     * <p>
     * <p>
     * - https://vt100.net/docs/vt220-rm/chapter2.html#S2.5.3
     */
    private static final int ESC_DCS = 13;
    /** Escape processing: CSI > */
    private static final int ESC_CSI_QUESTIONMARK_ARG_DOLLAR = 14;
    /** Escape processing: CSI $ARGS ' ' */
    private static final int ESC_CSI_ARGS_SPACE = 15;
    /** Escape processing: CSI $ARGS '*' */
    private static final int ESC_CSI_ARGS_ASTERIX = 16;
    /** Escape processing: CSI " */
    private static final int ESC_CSI_DOUBLE_QUOTE = 17;
    /** Escape processing: CSI ' */
    private static final int ESC_CSI_SINGLE_QUOTE = 18;
    /** Escape processing: CSI ! */
    private static final int ESC_CSI_EXCLAMATION = 19;
    /**
     * Escape processing: `ESC _` for Application Program Command (APC).
     * <p>
     * `APC` commands are in the format `APC data ST` where `ST` is the string terminator passed as `ESC \`.
     * `data` is application defined raw data without any specific standards.
     * <p>
     * If an `APC` escape sequence is received, then {@link #mEscapeState} is set to {@link #ESC_APC}
     * and {@link #receiveApc(int)} is called by {@link #processCodePoint(int)}.
     * - By default it will add bytes received after `APC` escape sequence to {@link #mTerminalControlArgs}.
     * - If an `ESC` is received, then {@link #mEscapeState} is set to {@link #ESC_APC__ESC} and
     *   {@link #receiveApcEsc(int)} is called for the next code point.
     *   - If the next code point is a `\` for `ST`, then {@link #doApc()} is called to
     *     process the APC command.
     *   - If the next code point is not a `\`, then {@link #mEscapeState} is set back to
     *     {@link #ESC_APC} as `ESC` may be part of command data as so it is added to
     *     {@link #mTerminalControlArgs}, and for later code points {@link #receiveApc(int)} is called
     *     instead.
     * <p>
     * The only APC commands supported are the kitty graphics protocol `APC _G` commands, check
     * {@link #doApcKittyGraphics(KittyImage)} for more info. All other APC commands are parsed, but
     * ignored.
     * <p>
     * - https://invisible-island.net/xterm/ctlseqs/ctlseqs.html#h3-Application-Program-Command-functions
     */
    private static final int ESC_APC = 20;
    /** Escape processing: `ESC` received while receiving a {@link #ESC_APC} command.  */
    private static final int ESC_APC__ESC = 21;
    /** Escape processing: ESC [ <parameter bytes> */
    private static final int ESC_CSI_UNSUPPORTED_PARAMETER_BYTE = 22;
    /** Escape processing: ESC [ <parameter bytes> <intermediate bytes> */
    private static final int ESC_CSI_UNSUPPORTED_INTERMEDIATE_BYTE = 23;

    /** The number of parameter arguments including colon separated sub-parameters. */
    private static final int MAX_ESCAPE_PARAMETERS = 32;

    /** DECSET 1 - application cursor keys. */
    private static final int DECSET_BIT_APPLICATION_CURSOR_KEYS = 1;
    private static final int DECSET_BIT_REVERSE_VIDEO = 1 << 1;
    /**
     * http://www.vt100.net/docs/vt510-rm/DECOM: "When DECOM is set, the home cursor position is at the upper-left
     * corner of the screen, within the margins. The starting point for line numbers depends on the current top margin
     * setting. The cursor cannot move outside of the margins. When DECOM is reset, the home cursor position is at the
     * upper-left corner of the screen. The starting point for line numbers is independent of the margins. The cursor
     * can move outside of the margins."
     */
    private static final int DECSET_BIT_ORIGIN_MODE = 1 << 2;
    /**
     * http://www.vt100.net/docs/vt510-rm/DECAWM: "If the DECAWM function is set, then graphic characters received when
     * the cursor is at the right border of the page appear at the beginning of the next line. Any text on the page
     * scrolls up if the cursor is at the end of the scrolling region. If the DECAWM function is reset, then graphic
     * characters received when the cursor is at the right border of the page replace characters already on the page."
     */
    private static final int DECSET_BIT_AUTOWRAP = 1 << 3;
    /** DECSET 25 - if the cursor should be enabled, {@link #isCursorEnabled()}. */
    private static final int DECSET_BIT_CURSOR_ENABLED = 1 << 4;
    private static final int DECSET_BIT_APPLICATION_KEYPAD = 1 << 5;
    /** DECSET 1000 - if to report mouse press&release events. */
    private static final int DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE = 1 << 6;
    /** DECSET 1002 - like 1000, but report moving mouse while pressed. */
    private static final int DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT = 1 << 7;
    /** DECSET 1004 - if to report focus changes, {@link #reportFocusChange(boolean)}. */
    private static final int DECSET_BIT_SEND_FOCUS_EVENTS = 1 << 8;
    /** DECSET 1006 - SGR-like mouse protocol (the modern sane choice). */
    private static final int DECSET_BIT_MOUSE_PROTOCOL_SGR = 1 << 9;
    /** DECSET 2004 - see {@link #paste(String)} */
    private static final int DECSET_BIT_BRACKETED_PASTE_MODE = 1 << 10;
    /** Toggled with DECLRMM - http://www.vt100.net/docs/vt510-rm/DECLRMM */
    private static final int DECSET_BIT_LEFTRIGHT_MARGIN_MODE = 1 << 11;
    /** Not really DECSET bit... - http://www.vt100.net/docs/vt510-rm/DECSACE */
    private static final int DECSET_BIT_RECTANGULAR_CHANGEATTRIBUTE = 1 << 12;
    /** DECSET 2026 - Synchronized Output (?2026 h/l). */
    private static final int DECSET_BIT_SYNCHRONIZED_OUTPUT = 1 << 13;
    /**
     * DECSET 80 - Sixel Display Mode (DECSDM). Set: sixel scrolling is disabled, images are drawn
     * at the top left of the screen, clipped at its bottom, and the cursor does not move, as xterm
     * does.
     */
    private static final int DECSET_BIT_SIXEL_DISPLAY_MODE = 1 << 14;
    /** DECSET 1070 - Each sixel image gets its own color registers. Set by default, as in xterm. */
    private static final int DECSET_BIT_SIXEL_PRIVATE_COLOR_REGISTERS = 1 << 15;
    /** DECSET 8452 - Sixel scrolling leaves the cursor to the right of the image, on its last row. */
    private static final int DECSET_BIT_SIXEL_CURSOR_RIGHT = 1 << 16;


    private String mTitle;
    private final Stack<String> mTitleStack = new Stack<>();

    /** The cursor position. Between (0,0) and (mRows-1, mColumns-1). */
    private int mCursorRow, mCursorCol;

    /** The number of character rows and columns in the terminal screen. */
    public int mRows, mColumns;

    /** Size of a terminal cell in pixels. */
    private int mCellWidthPixels, mCellHeightPixels;

    /** The number of terminal transcript rows that can be scrolled back to. */
    public static final int TERMINAL_TRANSCRIPT_ROWS_MIN = 100;
    public static final int TERMINAL_TRANSCRIPT_ROWS_MAX = 50000;
    public static final int DEFAULT_TERMINAL_TRANSCRIPT_ROWS = 2000;


    /* The supported terminal cursor styles. */

    public static final int TERMINAL_CURSOR_STYLE_BLOCK = 0;
    public static final int TERMINAL_CURSOR_STYLE_UNDERLINE = 1;
    public static final int TERMINAL_CURSOR_STYLE_BAR = 2;
    public static final int DEFAULT_TERMINAL_CURSOR_STYLE = TERMINAL_CURSOR_STYLE_BLOCK;
    public static final Integer[] TERMINAL_CURSOR_STYLES_LIST = new Integer[]{TERMINAL_CURSOR_STYLE_BLOCK, TERMINAL_CURSOR_STYLE_UNDERLINE, TERMINAL_CURSOR_STYLE_BAR};

    /** The terminal cursor styles. */
    private int mCursorStyle = DEFAULT_TERMINAL_CURSOR_STYLE;


    /** The normal screen buffer. Stores the characters that appear on the screen of the emulated terminal. */
    private final TerminalBuffer mMainBuffer;
    /**
     * The alternate screen buffer, exactly as large as the display and contains no additional saved lines (so that when
     * the alternate screen buffer is active, you cannot scroll back to view saved lines).
     * <p>
     * See http://www.xfree86.org/current/ctlseqs.html#The%20Alternate%20Screen%20Buffer
     */
    final TerminalBuffer mAltBuffer;
    /**
     * The `OSC 8` hyperlink that is applied to the text that is written, or `null` if there is none.
     * It is set by {@code OSC 8 ; params ; URI ST} and ended by an `OSC 8` with an empty URI, and is
     * dropped on a terminal reset and when switching between the main and alternate screen.
     * Setting it only attaches the link to the cells that are written afterwards, nothing is opened.
     */
    private TerminalHyperlink mCurrentHyperlink;
    /** OSC 7769: a tmux window report, from the TermuxPP tmux plugin. */
    public static final int OSC_TMUX_WINDOWS = 7769;
    /** Whether tmux reported windows since the alternate screen was entered, so leaving it clears them. */
    private boolean mTmuxWindowsReported;
    private ZellijTabBar mZellijTabBar;
    /** OSC 99 desktop notifications whose chunks are still arriving. */
    private final TerminalNotification.Assembler mNotifications = new TerminalNotification.Assembler();

    /** The current screen buffer, pointing at either {@link #mMainBuffer} or {@link #mAltBuffer}. */
    private TerminalBuffer mScreen;

    /** The terminal session this emulator is bound to. */
    private final TerminalOutput mSession;

    TerminalSessionClient mClient;

    /** Keeps track of the current argument of the current escape sequence. Ranges from 0 to MAX_ESCAPE_PARAMETERS-1. */
    private int mArgIndex;
    /** Holds the arguments of the current escape sequence. */
    private final int[] mArgs = new int[MAX_ESCAPE_PARAMETERS];
    /** Holds the bit flags which arguments are sub parameters (after a colon) - bit N is set if <code>mArgs[N]</code> is a sub parameter. */
    private int mArgsSubParamsBitSet = 0;



    /**
     * The initial capacity for {@link #mTerminalControlArgs}.
     */
    private static final int TERMINAL_CONTROL_ARGS__INITIAL_CAPACITY = 16;

    /**
     * The default max length for {@link #mTerminalControlArgs}.
     * Needs to be large enough to contain reasonable OSC 52 pastes, sixel and iterm images data.
     */
    private static final int TERMINAL_CONTROL_ARGS__DEFAULT_MAX_LENGTH = 16384;

    /**
     * The max length for {@link #mTerminalControlArgs} used by {@link #collectTerminalControlArgs(int)}.
     */
    private int mTerminalControlArgsMaxLength = TERMINAL_CONTROL_ARGS__DEFAULT_MAX_LENGTH;

    /** The terminal control arguments string buffer, like for OSC, DCS, APC commands. */
    private StringBuilder mTerminalControlArgs = new StringBuilder(TERMINAL_CONTROL_ARGS__INITIAL_CAPACITY);



    /**
     * The integer Operating System Command `type` received as `ESC ] type ;`.
     * This will be set as soon as `type` followed by `;` is received, and before any further
     * optional parameters are received.
     */
    private int mOscType = -1;

    /**
     * If `true`, then `processCodePoint()` will directly call `receiveOsc()` as a fast path
     * without additional checks.
     *
     * Can be enabled for OSC commands via {@link #setOscTypeVariables()}.
     */
    private boolean mIsFastPathOsc = false;

    /**
     * If `true`, then `processCodePoint()` will not print any CR/LF characters received.
     * This is ignored if `mIsFastPathOsc` is already `true` for a command.
     *
     * Can be enabled for OSC commands via {@link #setOscTypeVariables()}.
     */
    private boolean mIgnoreCrLfForOsc = false;


    /**
     * If `true`, then `processCodePoint()` will directly call `doDcs()` as a fast path
     * without additional checks.
     *
     * Can be enabled for DCS commands via {@link #doDcs(int)}.
     */
    private boolean mIsFastPathDcs = false;

    /** Whether processing an `ESC` for a DCS command. */
    private boolean ESC_DCS__ESC = false;


    /** Whether processing a sixel `DCS q s..s ST` or `DCS P1; P2; P3; q s..s ST` command to create a {@link TerminalSixel}. */
    private boolean ESC_DCS__SIXEL = false;

    /** Whether to check if sixel command is being received when processing a DCS command. */
    private boolean ESC_DCS__CHECK_IF_SIXEL = true;

    /**
     * The sixel color registers that images share while {@link #DECSET_BIT_SIXEL_PRIVATE_COLOR_REGISTERS}
     * is reset, so that colors one image defines are used by the next.
     */
    private final int[] mSixelSharedColorMap = TerminalSixel.newColorMap();

    /** The command part number in case a long sixel command was broken into parts for processing. */
    private int mSixelCommandPartNum;

    /**
     * The capacity to set for {@link #mTerminalControlArgs} used to store sixel commands before processing.
     *
     * See also {@link #ensureTerminalControlArgsCapacity(int)}.
     */
    private Integer mSixelArgsCapacity;

    /**
     * The initial capacity for sixel args stored in {@link #mTerminalControlArgs}.
     */
    private static final int SIXEL_ARGS__INITIAL_CAPACITY = 256;



    /** The {@link ITermImage} if an iTerm image command is being processed. */
    private ITermImage mITermImage;



    /** The {@link #ESC_APC} command type is not known yet. */
    private static final int APC_TYPE__NONE = -1;
    /** The {@link #ESC_APC} command is not supported and its arguments will be ignored. */
    private static final int APC_TYPE__UNSUPPORTED = 0;
    /** The {@link #ESC_APC} command is a kitty graphics protocol `APC _G` command. */
    private static final int APC_TYPE__KITTY_GRAPHICS = 1;
    /**
     * The {@link #ESC_APC} command cannot be processed, like if its control data is too long, so the
     * rest of it is discarded instead of being printed on the terminal as text.
     */
    private static final int APC_TYPE__DISCARD = 2;

    /**
     * The Application Program Command `type` received as `ESC _ type`.
     * This will be set as soon as the first code point after the `APC` escape sequence is received.
     */
    private int mApcType = APC_TYPE__NONE;

    /**
     * The initial capacity for the control data of a kitty graphics command stored in
     * {@link #mTerminalControlArgs}. The `base64` encoded image data of a command is not stored in
     * it, so only the `key=value` pairs before the `;` need to fit, which is normally under 64
     * characters.
     */
    private static final int KITTY_GRAPHICS_CONTROL_DATA__INITIAL_CAPACITY = 128;

    /**
     * The max length of the control data of a kitty graphics command stored in
     * {@link #mTerminalControlArgs}, which is the `key=value` pairs before the `;` that starts the
     * `base64` encoded image data. The protocol defines around 25 keys with values of at most 10
     * digits, so `4KB` is far more than a client can have a use for, and a command with control data
     * longer than that is discarded instead of being printed on the terminal as text.
     *
     * The image data itself is not stored in {@link #mTerminalControlArgs} but is decoded as it is
     * received by {@link KittyImage#readImageChar(char)}, so the size of the image data a single
     * command can send is not limited, and is only bound in total by
     * {@link KittyImage#IMAGE_DATA__MAX_LENGTH}.
     */
    private static final int KITTY_GRAPHICS_CONTROL_DATA__MAX_LENGTH = 4 * 1024;

    /**
     * The {@link KittyImage} if a kitty graphics image is being received with multiple commands,
     * which is the case if the `m=1` key was passed with the last command received for the image.
     */
    private KittyImage mKittyImage;

    /**
     * The {@link KittyImage} of the kitty graphics command whose `base64` encoded image data is
     * currently being received, which is set as soon as the `;` that ends the control data of the
     * command has been received, and unset when the command has been processed.
     */
    private KittyImage mKittyGraphicsPayload;

    /**
     * The image data transmitted for a kitty graphics image id, which is kept so that the image can
     * be displayed again with an `a=p` command without transmitting it again.
     */
    private static final class KittyStoredImage implements TerminalBitmap.KittyAnimationSource {

        /** The image format the image data was transmitted with, check {@link KittyImage#getFormat()}. */
        final int mFormat;

        /** The image data, which is the raw pixel data for {@link KittyImage#isRawFormat()} formats. */
        final byte[] mImage;

        /** The width and height in pixels of the image data, only set for the raw formats. */
        final int mPixelWidth, mPixelHeight;

        /** The non-unique image number passed with the `I` key, or {@link KittyImage#IMAGE_NUMBER__NONE}. */
        final long mImageNumber;

        /** Lazily decoded base bitmap for animation & Unicode placeholder rendering. */
        Bitmap mDecodedBitmap;

        /** Extra animation frames (index 0 = frame 2, index 1 = frame 3, ...). */
        final List<KittyAnimationFrame> mFrames = new ArrayList<>();
        /**
         * The gap of the first frame in milliseconds. A gap of `0` makes a frame gapless: it is
         * skipped when the animation plays. The first frame has no gap until `a=a` sets one, as
         * in kitty.
         */
        int mBaseFrameGapMs = 0;
        int mAnimState = ANIMATION_STATE__STOPPED;
        int mCurrentFrameIndex = 0; // 0 = base frame, 1+ = mFrames.get(idx - 1)
        /** The `v` key of `a=a`: `1` loops forever, `N > 1` plays the animation `N - 1` times. */
        long mLoopCount = 1;
        /** How many more times the animation plays before it stops, if {@link #mLoopCount} > 1. */
        long mLoopsRemaining = 0;
        long mLastFrameTimeMs = 0;

        private boolean mDecodeFailed = false;

        KittyStoredImage(int format, byte[] image, int pixelWidth, int pixelHeight, long imageNumber) {
            mFormat = format;
            mImage = image;
            mPixelWidth = pixelWidth;
            mPixelHeight = pixelHeight;
            mImageNumber = imageNumber;
        }

        synchronized Bitmap getOrDecodeBaseBitmap() {
            if (mDecodedBitmap != null || mDecodeFailed) return mDecodedBitmap;
            mDecodedBitmap = decodeKittyBitmap(mFormat, mImage, mPixelWidth, mPixelHeight);
            // The renderer asks for every frame
            mDecodeFailed = mDecodedBitmap == null;
            return mDecodedBitmap;
        }

        synchronized Bitmap getFrameBitmap(int oneBasedFrame) {
            if (oneBasedFrame <= 1) return getOrDecodeBaseBitmap();
            int idx = oneBasedFrame - 2;
            if (idx >= 0 && idx < mFrames.size()) {
                return mFrames.get(idx).mBitmap;
            }
            return null;
        }

        synchronized int getFrameGapMs(int zeroBasedFrameIndex) {
            if (zeroBasedFrameIndex <= 0) return mBaseFrameGapMs;
            int idx = zeroBasedFrameIndex - 1;
            if (idx >= 0 && idx < mFrames.size()) {
                return mFrames.get(idx).mGapMs;
            }
            return 0;
        }

        /** Set the gap of a frame from a `z` key: a negative gap makes the frame gapless. */
        synchronized void setFrameGapMs(int oneBasedFrame, int gapMs) {
            int gap = Math.max(0, gapMs);
            if (oneBasedFrame <= 1) {
                mBaseFrameGapMs = gap;
            } else {
                int idx = oneBasedFrame - 2;
                if (idx >= 0 && idx < mFrames.size()) {
                    mFrames.get(idx).mGapMs = gap;
                }
            }
        }

        /** Start counting the plays of {@link #mLoopCount} again, as stopping the animation does. */
        synchronized void resetLoops() {
            mLoopsRemaining = mLoopCount > 1 ? mLoopCount - 1 : 0;
        }

        private boolean isPlayingLocked() {
            return (mAnimState == ANIMATION_STATE__LOADING || mAnimState == ANIMATION_STATE__RUNNING) &&
                getTotalFrames() > 1 && hasFrameWithGapLocked();
        }

        private boolean hasFrameWithGapLocked() {
            for (int i = 0; i < getTotalFrames(); i++) {
                if (getFrameGapMs(i) > 0) return true;
            }
            return false;
        }

        /** Whether a loading animation waits on its last frame for more frames. */
        private boolean isWaitingForFramesLocked() {
            return mAnimState == ANIMATION_STATE__LOADING && mCurrentFrameIndex >= getTotalFrames() - 1;
        }

        synchronized int getTotalFrames() {
            return 1 + mFrames.size();
        }

        private void advanceAnimationLocked() {
            if (!isPlayingLocked()) return;
            long now = System.currentTimeMillis();
            if (mLastFrameTimeMs == 0) {
                mLastFrameTimeMs = now;
                return;
            }
            int total = getTotalFrames();
            // Gapless frames are skipped over, so at most every frame is passed once per step
            // without time passing, which also ends the loop if all frames are gapless.
            int gaplessSteps = 0;
            while (true) {
                int gap = getFrameGapMs(mCurrentFrameIndex);
                if (gap > 0) {
                    if (now - mLastFrameTimeMs < gap) return;
                    mLastFrameTimeMs += gap;
                    gaplessSteps = 0;
                } else if (++gaplessSteps > total) {
                    return;
                }

                int next = mCurrentFrameIndex + 1;
                if (next >= total) {
                    if (mAnimState == ANIMATION_STATE__LOADING) {
                        // Wait on the last frame until more frames arrive.
                        mLastFrameTimeMs = now;
                        return;
                    }
                    if (mLoopCount > 1 && --mLoopsRemaining <= 0) {
                        mAnimState = ANIMATION_STATE__STOPPED;
                        resetLoops();
                        return;
                    }
                    next = 0;
                }
                mCurrentFrameIndex = next;
            }
        }

        private int mFrameVersion = 0;
        private int mCachedScaledFrameIndex = -1;
        private int mCachedScaledFrameVersion = -1;
        private int mCachedScaledKey = 0;
        private Bitmap mCachedScaledBitmap;

        @Override
        public synchronized boolean hasAnimationFrames() {
            return !mFrames.isEmpty() || mFrameVersion > 0;
        }

        @Override
        public synchronized Bitmap getCurrentBitmap(int sourceX, int sourceY, int sourceWidth, int sourceHeight,
                                                    int widthPixels, int heightPixels, boolean preserveAspectRatio) {
            advanceAnimationLocked();
            Bitmap raw = getFrameBitmap(mCurrentFrameIndex + 1);
            if (raw == null) return null;
            int cacheKey = (((((sourceX * 31 + sourceY) * 31 + sourceWidth) * 31 + sourceHeight) * 31 +
                widthPixels) * 31 + heightPixels) * 2 + (preserveAspectRatio ? 1 : 0);
            if (mCachedScaledBitmap != null && mCachedScaledFrameIndex == mCurrentFrameIndex
                && mCachedScaledFrameVersion == mFrameVersion && mCachedScaledKey == cacheKey) {
                return mCachedScaledBitmap;
            }
            Bitmap result = raw;
            int bw = result.getWidth();
            int bh = result.getHeight();
            if (sourceX > 0 || sourceY > 0 || sourceWidth > 0 || sourceHeight > 0) {
                int sx = Math.max(0, Math.min(sourceX, bw - 1));
                int sy = Math.max(0, Math.min(sourceY, bh - 1));
                int sw = sourceWidth > 0 ? Math.min(sourceWidth, bw - sx) : (bw - sx);
                int sh = sourceHeight > 0 ? Math.min(sourceHeight, bh - sy) : (bh - sy);
                if (sw > 0 && sh > 0 && (sx != 0 || sy != 0 || sw != bw || sh != bh)) {
                    result = Bitmap.createBitmap(result, sx, sy, sw, sh);
                    bw = sw;
                    bh = sh;
                }
            }
            if (widthPixels > 0 || heightPixels > 0) {
                int tw = widthPixels;
                int th = heightPixels;
                if (preserveAspectRatio) {
                    double wf = widthPixels > 0 ? (double) widthPixels / bw : 9999.0;
                    double hf = heightPixels > 0 ? (double) heightPixels / bh : 9999.0;
                    double f = Math.min(wf, hf);
                    tw = Math.max(1, (int) (f * bw));
                    th = Math.max(1, (int) (f * bh));
                } else {
                    if (tw <= 0) tw = bw;
                    if (th <= 0) th = bh;
                }
                if (tw != bw || th != bh) {
                    if (!TerminalBitmap.canDraw(tw, th)) return null;
                    result = Bitmap.createScaledBitmap(result, tw, th, true);
                }
            }
            mCachedScaledFrameIndex = mCurrentFrameIndex;
            mCachedScaledFrameVersion = mFrameVersion;
            mCachedScaledKey = cacheKey;
            mCachedScaledBitmap = result;
            return result;
        }

        @Override
        public synchronized int getNextFrameDelayMs() {
            if (!isPlayingLocked() || isWaitingForFramesLocked()) return -1;
            int gap = getFrameGapMs(mCurrentFrameIndex);
            if (gap <= 0) return 1;
            long elapsed = Math.max(0, System.currentTimeMillis() - mLastFrameTimeMs);
            return (int) Math.max(1, gap - elapsed);
        }
    }

    /** The `s` key of `a=a`: the animation is stopped. */
    private static final int ANIMATION_STATE__STOPPED = 1;
    /** The `s` key of `a=a`: the animation plays, and waits on its last frame for more frames. */
    private static final int ANIMATION_STATE__LOADING = 2;
    /** The `s` key of `a=a`: the animation plays and loops. */
    private static final int ANIMATION_STATE__RUNNING = 3;
    /** The gap of a frame that `a=f` creates without a `z` key, in milliseconds. */
    private static final int ANIMATION_FRAME_GAP__DEFAULT_MS = 40;

    private static final class KittyAnimationFrame {
        Bitmap mBitmap;
        int mGapMs;

        KittyAnimationFrame(Bitmap bitmap, int gapMs) {
            mBitmap = bitmap;
            mGapMs = Math.max(0, gapMs);
        }
    }

    /** Virtual placement created with `U=1` for Unicode placeholders (`U+10EEEE`). */
    public static final class KittyVirtualPlacement {
        public final long mImageId;
        public final long mPlacementId;
        public final long mImageNumber;
        public final int mCols;
        public final int mRows;
        public final int mSourceX;
        public final int mSourceY;
        public final int mSourceWidth;
        public final int mSourceHeight;
        public final int mWidthPixels;
        public final int mHeightPixels;
        public final boolean mPreserveAspectRatio;
        public final int mZIndex;
        public final int mOffsetX;
        public final int mOffsetY;

        KittyVirtualPlacement(long imageId, long placementId, long imageNumber, int cols, int rows,
                              int sourceX, int sourceY, int sourceWidth, int sourceHeight,
                              int widthPixels, int heightPixels, boolean preserveAspectRatio,
                              int zIndex, int offsetX, int offsetY) {
            mImageId = imageId;
            mPlacementId = placementId;
            mImageNumber = imageNumber;
            mCols = cols;
            mRows = rows;
            mSourceX = sourceX;
            mSourceY = sourceY;
            mSourceWidth = sourceWidth;
            mSourceHeight = sourceHeight;
            mWidthPixels = widthPixels;
            mHeightPixels = heightPixels;
            mPreserveAspectRatio = preserveAspectRatio;
            mZIndex = zIndex;
            mOffsetX = offsetX;
            mOffsetY = offsetY;
        }
    }

    /**
     * A relative placement whose chain of parents ends at a virtual placement. It is not drawn
     * into the screen cells like other placements, since the Unicode placeholders that position its
     * parent can move, but positioned relative to them each time the screen is drawn.
     */
    public static final class KittyFloatingPlacement {
        public final long mImageId;
        public final long mPlacementId;
        public final long mImageNumber;
        public final long mParentImageId;
        public final long mParentPlacementId;
        public final int mParentOffsetCols;
        public final int mParentOffsetRows;
        public final int mSourceX;
        public final int mSourceY;
        public final int mSourceWidth;
        public final int mSourceHeight;
        public final int mWidthPixels;
        public final int mHeightPixels;
        public final boolean mPreserveAspectRatio;
        public final int mZIndex;
        public final int mOffsetX;
        public final int mOffsetY;
        /** The command that created the placement, to place it again if its parent is replaced. */
        final KittyImage mCommand;

        KittyFloatingPlacement(KittyImage kittyImage, long imageNumber, int cellWidthPixels, int cellHeightPixels) {
            mCommand = kittyImage;
            mImageId = kittyImage.getImageId();
            mPlacementId = kittyImage.getPlacementId();
            mImageNumber = imageNumber;
            mParentImageId = kittyImage.getParentImageId();
            mParentPlacementId = kittyImage.getParentPlacementId();
            mParentOffsetCols = kittyImage.getParentOffsetCols();
            mParentOffsetRows = kittyImage.getParentOffsetRows();
            mSourceX = kittyImage.getSourceX();
            mSourceY = kittyImage.getSourceY();
            mSourceWidth = kittyImage.getSourceWidth();
            mSourceHeight = kittyImage.getSourceHeight();
            mWidthPixels = kittyImage.getWidthPixels(cellWidthPixels);
            mHeightPixels = kittyImage.getHeightPixels(cellHeightPixels);
            mPreserveAspectRatio = kittyImage.shouldPreserveAspectRatio();
            mZIndex = kittyImage.getZIndex();
            mOffsetX = (int) kittyImage.getOffsetX();
            mOffsetY = (int) kittyImage.getOffsetY();
        }
    }

    /**
     * The top left cell of the Unicode placeholders of the virtual placements, as the screen shows
     * them when a {@link KittyFloatingPlacement} is positioned.
     */
    public interface KittyPlaceholderOrigins {
        /**
         * The 0-based {@code (row, column)} of the top left cell of the virtual placement
         * {@code (imageId, placementId)}, or of any virtual placement of the image if
         * {@code placementId} is {@link KittyImage#PLACEMENT_ID__NONE}, or null if no placeholder of
         * it is shown.
         */
        int[] get(long imageId, long placementId);
    }

    private static Bitmap decodeKittyBitmap(int format, byte[] image, int pixelWidth, int pixelHeight) {
        if (image == null || image.length == 0) return null;
        if (format == KittyImage.FORMAT__PNG) {
            // What it is may be another format than PNG, whose size only the decoder tells.
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(image, 0, image.length, bounds);
            if (!TerminalBitmap.canDraw(bounds.outWidth, bounds.outHeight)) return null;
            return BitmapFactory.decodeByteArray(image, 0, image.length);
        }
        if (pixelWidth <= 0 || pixelHeight <= 0 || !TerminalBitmap.canDraw(pixelWidth, pixelHeight)) return null;
        int bpp = KittyImage.getBytesPerPixel(format);
        if (bpp <= 0 || image.length < (long) pixelWidth * pixelHeight * bpp) return null;
        int[] colors = new int[pixelWidth * pixelHeight];
        if (bpp == 4) {
            for (int i = 0; i < colors.length; i++) {
                int off = i * 4;
                int r = image[off] & 0xFF;
                int g = image[off + 1] & 0xFF;
                int b = image[off + 2] & 0xFF;
                int a = image[off + 3] & 0xFF;
                colors[i] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        } else {
            for (int i = 0; i < colors.length; i++) {
                int off = i * 3;
                int r = image[off] & 0xFF;
                int g = image[off + 1] & 0xFF;
                int b = image[off + 2] & 0xFF;
                colors[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        return Bitmap.createBitmap(colors, pixelWidth, pixelHeight, Bitmap.Config.ARGB_8888);
    }

    /**
     * The images transmitted for kitty graphics image ids with the `a=t` and `a=T` actions.
     * The map is in insertion order so that the oldest images can be evicted first if
     * {@link #KITTY_IMAGES__MAX_COUNT} or {@link #KITTY_IMAGES__MAX_TOTAL_SIZE} is exceeded.
     */
    private final LinkedHashMap<Long, KittyStoredImage> mKittyImages = new LinkedHashMap<>();
    private final LinkedHashMap<String, KittyVirtualPlacement> mKittyVirtualPlacements = new LinkedHashMap<>();
    private long mNextKittyImageId = 1;

    /**
     * The commands of the relative placements (`P`, `Q`, `H` and `V` keys), oldest first, so that
     * they can be placed again next to their parent when it is replaced by a placement with the
     * same image and placement id. Entries whose placement is gone are pruned then.
     */
    private final List<KittyImage> mKittyRelativePlacements = new ArrayList<>();

    /**
     * The {@link KittyFloatingPlacement}s, keyed by `imageId:placementId`, or by a unique key for
     * the placements without a placement id, of which an image may have several.
     */
    private final LinkedHashMap<String, KittyFloatingPlacement> mKittyFloatingPlacements = new LinkedHashMap<>();
    private long mNextKittyFloatingPlacementKey = 1;

    /** The longest chain of parents a relative placement may have; the protocol requires at least 8. */
    private static final int KITTY_RELATIVE_PLACEMENT__MAX_DEPTH = 16;

    /** The combined size in bytes of all the image data stored in {@link #mKittyImages}. */
    private int mKittyImagesTotalSize;

    /** The max number of images whose data is stored in {@link #mKittyImages}. */
    private static final int KITTY_IMAGES__MAX_COUNT = 512;

    /** The max combined size in bytes of all the image data stored in {@link #mKittyImages}. */
    private static final int KITTY_IMAGES__MAX_TOTAL_SIZE = 32 * 1024 * 1024;



    /**
     * True if the current escape sequence should continue, false if the current escape sequence should be terminated.
     * Used when parsing a single character.
     */
    private boolean mContinueSequence;

    /** The current state of the escape sequence state machine. One of the ESC_* constants. */
    private int mEscapeState;

    private final SavedScreenState mSavedStateMain = new SavedScreenState();
    private final SavedScreenState mSavedStateAlt = new SavedScreenState();

    /** http://www.vt100.net/docs/vt102-ug/table5-15.html */
    private boolean mUseLineDrawingG0, mUseLineDrawingG1, mUseLineDrawingUsesG0 = true;

    /**
     * @see TerminalEmulator#mapDecSetBitToInternalBit(int)
     */
    private int mCurrentDecSetFlags, mSavedDecSetFlags;

    /**
     * If insert mode (as opposed to replace mode) is active. In insert mode new characters are inserted, pushing
     * existing text to the right. Characters moved past the right margin are lost.
     */
    private boolean mInsertMode;

    /** An array of tab stops. mTabStop[i] is true if there is a tab stop set for column i. */
    private boolean[] mTabStop;

    /**
     * Top margin of screen for scrolling ranges from 0 to mRows-2. Bottom margin ranges from mTopMargin + 2 to mRows
     * (Defines the first row after the scrolling region). Left/right margin in [0, mColumns].
     */
    private int mTopMargin, mBottomMargin, mLeftMargin, mRightMargin;

    /**
     * If the next character to be emitted will be automatically wrapped to the next line. Used to disambiguate the case
     * where the cursor is positioned on the last column (mColumns-1). When standing there, a written character will be
     * output in the last column, the cursor not moving but this flag will be set. When outputting another character
     * this will move to the next line.
     */
    private boolean mAboutToAutoWrap;

    /**
     * If the cursor blinking is enabled. It requires cursor itself to be enabled, which is controlled
     * byt whether {@link #DECSET_BIT_CURSOR_ENABLED} bit is set or not.
     */
    private boolean mCursorBlinkingEnabled;

    /**
     * If currently cursor should be in a visible state or not if {@link #mCursorBlinkingEnabled}
     * is {@code true}.
     */
    private boolean mCursorBlinkState;

    /**
     * Current foreground, background and underline colors. Can either be a color index in [0,259] or a truecolor (24-bit) value.
     * For a 24-bit value the top byte (0xff000000) is set.
     *
     * <p>Note that the underline color is currently parsed but not yet used during rendering.
     *
     * @see TextStyle
     */
    int mForeColor, mBackColor, mUnderlineColor;

    /** Current {@link TextStyle} effect. */
    int mEffect;

    /**
     * The number of scrolled lines since last calling {@link #clearScrollCounter()}. Used for moving selection up along
     * with the scrolling text.
     */
    private int mScrollCounter = 0;

    /** The cached value for this emulator for `TerminalView.mTopRow` as sessions/emulators may be switched.*/
    private int mTopRow;

    /** If automatic scrolling of terminal is disabled */
    private boolean mAutoScrollDisabled;

    long mSyncOutputStartNs;
    static final long SYNC_OUTPUT_MAX_HOLD_NS = 100_000_000L;

    private byte mUtf8ToFollow, mUtf8Index;
    private final byte[] mUtf8InputBuffer = new byte[4];
    private int mLastEmittedCodePoint = -1;

    public final TerminalColors mColors = new TerminalColors();

    private static final String LOG_TAG = "TerminalEmulator";

    private boolean isDecsetInternalBitSet(int bit) {
        return (mCurrentDecSetFlags & bit) != 0;
    }

    private void setDecsetinternalBit(int internalBit, boolean set) {
        if (set) {
            // The mouse modes are mutually exclusive.
            if (internalBit == DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE) {
                setDecsetinternalBit(DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT, false);
            } else if (internalBit == DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT) {
                setDecsetinternalBit(DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE, false);
            }
        }
        if (set) {
            mCurrentDecSetFlags |= internalBit;
        } else {
            mCurrentDecSetFlags &= ~internalBit;
        }
    }

    static int mapDecSetBitToInternalBit(int decsetBit) {
        switch (decsetBit) {
            case 1:
                return DECSET_BIT_APPLICATION_CURSOR_KEYS;
            case 5:
                return DECSET_BIT_REVERSE_VIDEO;
            case 6:
                return DECSET_BIT_ORIGIN_MODE;
            case 7:
                return DECSET_BIT_AUTOWRAP;
            case 25:
                return DECSET_BIT_CURSOR_ENABLED;
            case 66:
                return DECSET_BIT_APPLICATION_KEYPAD;
            case 69:
                return DECSET_BIT_LEFTRIGHT_MARGIN_MODE;
            case 1000:
                return DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE;
            case 1002:
                return DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT;
            case 1004:
                return DECSET_BIT_SEND_FOCUS_EVENTS;
            case 1006:
                return DECSET_BIT_MOUSE_PROTOCOL_SGR;
            case 2004:
                return DECSET_BIT_BRACKETED_PASTE_MODE;
            case 2026:
                return DECSET_BIT_SYNCHRONIZED_OUTPUT;
            case 80:
                return DECSET_BIT_SIXEL_DISPLAY_MODE;
            case 1070:
                return DECSET_BIT_SIXEL_PRIVATE_COLOR_REGISTERS;
            case 8452:
                return DECSET_BIT_SIXEL_CURSOR_RIGHT;
            default:
                return -1;
            // throw new IllegalArgumentException("Unsupported decset: " + decsetBit);
        }
    }

    private GhosttyTerminal ghostty;
    private int ghosttyViewport = Integer.MAX_VALUE;

    public static final class ImagePlacement {
        public final Bitmap bitmap;
        public final android.graphics.Rect source;
        public final int column, row, width, height, z, offsetX, offsetY;

        ImagePlacement(Bitmap bitmap, android.graphics.Rect source, int column, int row,
                       int width, int height, int z, int offsetX, int offsetY) {
            this.bitmap = bitmap;
            this.source = source;
            this.column = column;
            this.row = row;
            this.width = width;
            this.height = height;
            this.z = z;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
        }
    }

    boolean enableLibghostty(Integer transcriptRows) {
        try {
            ghostty = new GhosttyTerminal(mSession, mColumns, mRows, mCellWidthPixels,
                mCellHeightPixels, getTerminalTranscriptRows(transcriptRows), mColors.mCurrentColors);
            mScreen.setSnapshotLoader(this::ensureGhosttyRow);
            updateGhosttyScreen(0);
            return true;
        } catch (LinkageError | IllegalStateException e) {
            if (mClient != null)
                mClient.logWarn("TerminalEmulator", "Could not initialize libghostty: " + e);
            close();
            return false;
        }
    }

    public boolean isUsingLibghostty() {
        return ghostty != null;
    }

    void close() {
        if (ghostty != null) {
            mScreen.setSnapshotLoader(null);
            ghostty.close();
            ghostty = null;
        }
    }

    public java.util.List<ImagePlacement> getImagePlacements(int topRow) {
        if (ghostty == null) return java.util.Collections.emptyList();
        updateGhosttyScreen(topRow);
        return ghostty.readImages();
    }

    private void ensureGhosttyRow(int row) {
        if (row < ghosttyViewport || row >= ghosttyViewport + mRows) {
            int pagesFromBottom = row < 0 ? (row + 1) / mRows - 1 : 0;
            updateGhosttyScreen(pagesFromBottom * mRows);
        }
    }

    private void updateGhosttyScreen(int topRow) {
        mScreen.setSnapshotHistoryRows(ghostty.historyRows());
        topRow = Math.max(topRow, -mScreen.getActiveTranscriptRows());
        if (ghosttyViewport != topRow) {
            ghostty.readViewport(topRow, mScreen);
            ghosttyViewport = topRow;
        }
    }

    public TerminalEmulator(TerminalOutput session, int columns, int rows, int cellWidthPixels, int cellHeightPixels, Integer transcriptRows, TerminalSessionClient client) {
        mSession = session;
        mScreen = mMainBuffer = new TerminalBuffer(client, columns, getTerminalTranscriptRows(transcriptRows), rows);
        mAltBuffer = new TerminalBuffer(client, columns, rows, rows);
        mClient = client;
        mRows = rows;
        mColumns = columns;
        mCellWidthPixels = cellWidthPixels;
        mCellHeightPixels = cellHeightPixels;
        mTabStop = new boolean[mColumns];
        reset();
    }

    public void updateTerminalSessionClient(TerminalSessionClient client) {
        mClient = client;
        setCursorStyle();
        setCursorBlinkState(true);
    }



    public TerminalBuffer getScreen() {
        return mScreen;
    }

    public int getRows() {
        return mRows;
    }

    public int getColumns() {
        return mColumns;
    }

    public int getCellWidthPixels() {
        return mCellWidthPixels;
    }

    public int getCellHeightPixels() {
        return mCellHeightPixels;
    }

    public boolean isAlternateBufferActive() {
        if (ghostty != null) return ghostty.mode(1);
        return mScreen == mAltBuffer;
    }

    private int getTerminalTranscriptRows(Integer transcriptRows) {
        if (transcriptRows == null || transcriptRows < TERMINAL_TRANSCRIPT_ROWS_MIN || transcriptRows > TERMINAL_TRANSCRIPT_ROWS_MAX)
            return DEFAULT_TERMINAL_TRANSCRIPT_ROWS;
        else
            return transcriptRows;
    }



    /**
     * @param mouseButton one of the MOUSE_* constants of this class.
     */
    public void sendMouseEvent(int mouseButton, int column, int row, boolean pressed) {
        if (ghostty != null) {
            ghostty.mouse(mouseButton, column, row, pressed);
            return;
        }
        if (column < 1) column = 1;
        if (column > mColumns) column = mColumns;
        if (row < 1) row = 1;
        if (row > mRows) row = mRows;

        if (mouseButton == MOUSE_LEFT_BUTTON_MOVED && !isDecsetInternalBitSet(DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT)) {
            // Do not send tracking.
        } else if (isDecsetInternalBitSet(DECSET_BIT_MOUSE_PROTOCOL_SGR)) {
            mSession.write(String.format("\033[<%d;%d;%d" + (pressed ? 'M' : 'm'), mouseButton, column, row));
        } else {
            mouseButton = pressed ? mouseButton : 3; // 3 for release of all buttons.
            // Clip to screen, and clip to the limits of 8-bit data.
            boolean out_of_bounds = column > 255 - 32 || row > 255 - 32;
            if (!out_of_bounds) {
                byte[] data = {'\033', '[', 'M', (byte) (32 + mouseButton), (byte) (32 + column), (byte) (32 + row)};
                mSession.write(data, 0, data.length);
            }
        }
    }

    public void resize(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        if (ghostty != null) {
            mColumns = columns;
            mRows = rows;
            mCellWidthPixels = cellWidthPixels;
            mCellHeightPixels = cellHeightPixels;
            ghostty.resize(columns, rows, cellWidthPixels, cellHeightPixels);
            mScreen = new TerminalBuffer(mClient, columns, Math.max(rows, mMainBuffer.mTotalRows), rows);
            mScreen.setSnapshotLoader(this::ensureGhosttyRow);
            ghosttyViewport = Integer.MAX_VALUE;
            updateGhosttyScreen(0);
            return;
        }
        this.mCellWidthPixels = cellWidthPixels;
        this.mCellHeightPixels = cellHeightPixels;

        if (mRows == rows && mColumns == columns) {
            return;
        } else if (columns < 2 || rows < 2) {
            throw new IllegalArgumentException("rows=" + rows + ", columns=" + columns);
        }

        if (mRows != rows) {
            mRows = rows;
            mTopMargin = 0;
            mBottomMargin = mRows;
        }
        if (mColumns != columns) {
            int oldColumns = mColumns;
            mColumns = columns;
            boolean[] oldTabStop = mTabStop;
            mTabStop = new boolean[mColumns];
            setDefaultTabStops();
            int toTransfer = Math.min(oldColumns, columns);
            System.arraycopy(oldTabStop, 0, mTabStop, 0, toTransfer);
            mLeftMargin = 0;
            mRightMargin = mColumns;
        }

        resizeScreen();
    }

    private void resizeScreen() {
        final int[] cursor = {mCursorCol, mCursorRow};
        int newTotalRows = (mScreen == mAltBuffer) ? mRows : mMainBuffer.mTotalRows;
        mScreen.resize(mColumns, mRows, newTotalRows, cursor, getStyle(), isAlternateBufferActive());
        mCursorCol = cursor[0];
        mCursorRow = cursor[1];
    }

    public int getCursorRow() {
        if (ghostty != null) return ghostty.cursorRow();
        return mCursorRow;
    }

    public int getCursorCol() {
        if (ghostty != null) return ghostty.cursorColumn();
        return mCursorCol;
    }

    /** Get the terminal cursor style. It will be one of {@link #TERMINAL_CURSOR_STYLES_LIST} */
    public int getCursorStyle() {
        if (ghostty != null) return ghostty.cursorStyle();
        return mCursorStyle;
    }

    /** Set the terminal cursor style. */
    public void setCursorStyle() {
        Integer cursorStyle = null;

        if (mClient != null)
            cursorStyle = mClient.getTerminalCursorStyle();

        if (cursorStyle == null || !Arrays.asList(TERMINAL_CURSOR_STYLES_LIST).contains(cursorStyle))
            mCursorStyle = DEFAULT_TERMINAL_CURSOR_STYLE;
        else
            mCursorStyle = cursorStyle;
    }

    public boolean isReverseVideo() {
        return isDecsetInternalBitSet(DECSET_BIT_REVERSE_VIDEO);
    }

    public boolean isSynchronizedOutput() {
        return getDeferredScreenUpdateDelayMs() > 0L;
    }

    /** Returns the remaining synchronized-output hold, rounded up to milliseconds. */
    public long getDeferredScreenUpdateDelayMs() {
        if (!isDecsetInternalBitSet(DECSET_BIT_SYNCHRONIZED_OUTPUT)) return 0L;
        long now = System.nanoTime();
        if (mSyncOutputStartNs == 0L) mSyncOutputStartNs = now;
        long remainingNs = SYNC_OUTPUT_MAX_HOLD_NS - (now - mSyncOutputStartNs);
        if (remainingNs <= 0L) {
            doDecSetOrReset(false, 2026);
            return 0L;
        }
        return (remainingNs + 999_999L) / 1_000_000L;
    }



    public boolean isCursorEnabled() {
        if (ghostty != null) return ghostty.cursorVisible();
        return isDecsetInternalBitSet(DECSET_BIT_CURSOR_ENABLED);
    }
    public boolean shouldCursorBeVisible() {
        if (ghostty != null) return ghostty.cursorVisible() && (!mCursorBlinkingEnabled || mCursorBlinkState);
        if (!isCursorEnabled())
            return false;
        else
            return mCursorBlinkingEnabled ? mCursorBlinkState : true;
    }

    public void setCursorBlinkingEnabled(boolean cursorBlinkingEnabled) {
        this.mCursorBlinkingEnabled = cursorBlinkingEnabled;
    }

    public void setCursorBlinkState(boolean cursorBlinkState) {
        this.mCursorBlinkState = cursorBlinkState;
    }



    public boolean isKeypadApplicationMode() {
        return isDecsetInternalBitSet(DECSET_BIT_APPLICATION_KEYPAD);
    }

    public boolean isCursorKeysApplicationMode() {
        if (ghostty != null) return ghostty.mode(2);
        return isDecsetInternalBitSet(DECSET_BIT_APPLICATION_CURSOR_KEYS);
    }

    /** If mouse events are being sent as escape codes to the terminal. */
    public boolean isMouseTrackingActive() {
        if (ghostty != null) return ghostty.mode(8);
        return isDecsetInternalBitSet(DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE) || isDecsetInternalBitSet(DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT);
    }

    private void setDefaultTabStops() {
        for (int i = 0; i < mColumns; i++)
            mTabStop[i] = (i & 7) == 0 && i != 0;
    }

    /**
     * Accept bytes (typically from the pseudo-teletype) and process them.
     *
     * @param buffer a byte array containing the bytes to be processed
     * @param length the number of bytes in the array to process
     */
    public void append(byte[] buffer, int length) {
        if (ghostty != null) {
            int previousHistory = ghostty.historyRows();
            ghostty.feed(buffer, length, !isQuiet());
            mScrollCounter += Math.max(0, ghostty.historyRows() - previousHistory);
            ghosttyViewport = Integer.MAX_VALUE;
            updateGhosttyScreen(0);
            return;
        }
        for (int i = 0; i < length; i++)
            processByte(buffer[i]);
        if (mZellijTabBar != null)
            mZellijTabBar.update(isAlternateBufferActive() && isMouseTrackingActive() ? mScreen : null);
    }

    public boolean hasZellijControl(String id) {
        return mZellijTabBar != null && mZellijTabBar.canClick(id);
    }

    public void clickZellijControl(String id) {
        if (mZellijTabBar != null) mZellijTabBar.click(id);
    }

    private void processByte(byte byteToProcess) {
        if (mUtf8ToFollow > 0) {
            if ((byteToProcess & 0b11000000) == 0b10000000) {
                // 10xxxxxx, a continuation byte.
                mUtf8InputBuffer[mUtf8Index++] = byteToProcess;
                if (--mUtf8ToFollow == 0) {
                    byte firstByteMask = (byte) (mUtf8Index == 2 ? 0b00011111 : (mUtf8Index == 3 ? 0b00001111 : 0b00000111));
                    int codePoint = (mUtf8InputBuffer[0] & firstByteMask);
                    for (int i = 1; i < mUtf8Index; i++)
                        codePoint = ((codePoint << 6) | (mUtf8InputBuffer[i] & 0b00111111));
                    if (((codePoint <= 0b1111111) && mUtf8Index > 1) || (codePoint < 0b11111111111 && mUtf8Index > 2)
                        || (codePoint < 0b1111111111111111 && mUtf8Index > 3)) {
                        // Overlong encoding.
                        codePoint = UNICODE_REPLACEMENT_CHAR;
                    }

                    mUtf8Index = mUtf8ToFollow = 0;

                    if (codePoint >= 0x80 && codePoint <= 0x9F) {
                        // Sequence decoded to a C1 control character which we ignore. They are
                        // not used nowadays and increases the risk of messing up the terminal state
                        // on binary input. XTerm does not allow them in utf-8:
                        // "It is not possible to use a C1 control obtained from decoding the
                        // UTF-8 text" - http://invisible-island.net/xterm/ctlseqs/ctlseqs.html
                    } else {
                        switch (Character.getType(codePoint)) {
                            case Character.UNASSIGNED:
                            case Character.SURROGATE:
                                codePoint = UNICODE_REPLACEMENT_CHAR;
                        }
                        processCodePoint(codePoint);
                    }
                }
            } else {
                // Not a UTF-8 continuation byte so replace the entire sequence up to now with the replacement char:
                mUtf8Index = mUtf8ToFollow = 0;
                emitCodePoint(UNICODE_REPLACEMENT_CHAR);
                // The Unicode Standard Version 6.2 – Core Specification
                // (http://www.unicode.org/versions/Unicode6.2.0/ch03.pdf):
                // "If the converter encounters an ill-formed UTF-8 code unit sequence which starts with a valid first
                // byte, but which does not continue with valid successor bytes (see Table 3-7), it must not consume the
                // successor bytes as part of the ill-formed subsequence
                // whenever those successor bytes themselves constitute part of a well-formed UTF-8 code unit
                // subsequence."
                processByte(byteToProcess);
            }
        } else {
            if ((byteToProcess & 0b10000000) == 0) { // The leading bit is not set so it is a 7-bit ASCII character.
                processCodePoint(byteToProcess);
                return;
            } else if ((byteToProcess & 0b11100000) == 0b11000000) { // 110xxxxx, a two-byte sequence.
                mUtf8ToFollow = 1;
            } else if ((byteToProcess & 0b11110000) == 0b11100000) { // 1110xxxx, a three-byte sequence.
                mUtf8ToFollow = 2;
            } else if ((byteToProcess & 0b11111000) == 0b11110000) { // 11110xxx, a four-byte sequence.
                mUtf8ToFollow = 3;
            } else {
                // Not a valid UTF-8 sequence start, signal invalid data:
                processCodePoint(UNICODE_REPLACEMENT_CHAR);
                return;
            }
            mUtf8InputBuffer[mUtf8Index++] = byteToProcess;
        }
    }

    public void processCodePoint(int b) {
        mScreen.doTerminalBitmapsGC(300000);

        if (mEscapeState == ESC_OSC && mIsFastPathOsc) {
            mContinueSequence = false;
            receiveOsc(b);
            if (!mContinueSequence) mEscapeState = ESC_NONE;
            return;
        }

        if (mEscapeState == ESC_DCS && mIsFastPathDcs) {
            if (b == 27) { // ESC
                ESC_DCS__ESC = true;
                return;
            }
            mContinueSequence = false;
            doDcs(b);
            if (!mContinueSequence) mEscapeState = ESC_NONE;
            return;
        }

        // The Application Program-Control (APC) string might be arbitrary non-printable characters, so handle that early.
        if (mEscapeState == ESC_APC) {
            mContinueSequence = false;
            receiveApc(b);
            if (!mContinueSequence) mEscapeState = ESC_NONE;
            return;
        } else if (mEscapeState == ESC_APC__ESC) {
            mContinueSequence = false;
            receiveApcEsc(b);
            if (!mContinueSequence) mEscapeState = ESC_NONE;
            return;
        }

        switch (b) {
            case 0: // Null character (NUL, ^@). Do nothing.
                break;
            case 7: // Bell (BEL, ^G, \a). If in an OSC sequence, BEL may terminate a string; otherwise signal bell.
                if (mEscapeState == ESC_OSC)
                    receiveOsc(b);
                else
                    mSession.onBell();
                break;
            case 8: // Backspace (BS, ^H).
                if (mLeftMargin == mCursorCol) {
                    // Jump to previous line if it was auto-wrapped.
                    int previousRow = mCursorRow - 1;
                    if (previousRow >= 0 && mScreen.getLineWrap(previousRow)) {
                        mScreen.clearLineWrap(previousRow);
                        setCursorRowCol(previousRow, mRightMargin - 1);
                    }
                } else {
                    setCursorCol(mCursorCol - 1);
                }
                break;
            case 9: // Horizontal tab (HT, \t) - move to next tab stop, but not past edge of screen
                // XXX: Should perhaps use color if writing to new cells. Try with
                //       printf "\033[41m\tXX\033[0m\n"
                // The OSX Terminal.app colors the spaces from the tab red, but xterm does not.
                // Note that Terminal.app only colors on new cells, in e.g.
                //       printf "\033[41m\t\r\033[42m\tXX\033[0m\n"
                // the first cells are created with a red background, but when tabbing over
                // them again with a green background they are not overwritten.
                mCursorCol = nextTabStop(1);
                break;
            case 10: // Line feed (LF, \n).
            case 11: // Vertical tab (VT, \v).
            case 12: // Form feed (FF, \f).
                // Ignore CR/LF inside DCS by default (including sixel) or OSC if requested (like for iTerm).
                if (!
                    (mEscapeState == ESC_DCS ||
                    ((mEscapeState == ESC_OSC || mEscapeState == ESC_OSC__ESC) && mIgnoreCrLfForOsc))) {
                    doLinefeed();
                }
                break;
            case 13: // Carriage return (CR, \r).
                if (!
                    (mEscapeState == ESC_DCS ||
                    ((mEscapeState == ESC_OSC || mEscapeState == ESC_OSC__ESC) && mIgnoreCrLfForOsc))) {
                    setCursorCol(mLeftMargin);
                }
                break;
            case 14: // Shift Out (Ctrl-N, SO) → Switch to Alternate Character Set. This invokes the G1 character set.
                mUseLineDrawingUsesG0 = false;
                break;
            case 15: // Shift In (Ctrl-O, SI) → Switch to Standard Character Set. This invokes the G0 character set.
                mUseLineDrawingUsesG0 = true;
                break;
            case 24: // CAN.
            case 26: // SUB.
                if (mEscapeState != ESC_NONE) {
                    // FIXME: What is this??
                    mEscapeState = ESC_NONE;
                    emitCodePoint(127);
                }
                break;
            case 27: // ESC
                // Starts an escape sequence unless we're parsing a string
                if (mEscapeState == ESC_DCS) {
                    // XXX: Ignore escape when reading device control sequence, since it may be part of string terminator.
                    ESC_DCS__ESC = true;
                    return;
                } else if (mEscapeState != ESC_OSC) {
                    startEscapeSequence();
                } else {
                    receiveOsc(b);
                }
                break;
            default:
                mContinueSequence = false;
                switch (mEscapeState) {
                    case ESC_NONE:
                        if (b >= 32) emitCodePoint(b);
                        break;
                    case ESC:
                        doEsc(b);
                        break;
                    case ESC_POUND:
                        doEscPound(b);
                        break;
                    case ESC_SELECT_LEFT_PAREN: // Designate G0 Character Set (ISO 2022, VT100).
                        mUseLineDrawingG0 = (b == '0');
                        break;
                    case ESC_SELECT_RIGHT_PAREN: // Designate G1 Character Set (ISO 2022, VT100).
                        mUseLineDrawingG1 = (b == '0');
                        break;
                    case ESC_CSI:
                        doCsi(b);
                        break;
                    case ESC_CSI_UNSUPPORTED_PARAMETER_BYTE:
                    case ESC_CSI_UNSUPPORTED_INTERMEDIATE_BYTE:
                        doCsiUnsupportedParameterOrIntermediateByte(b);
                        break;
                    case ESC_CSI_EXCLAMATION:
                        if (b == 'p') { // Soft terminal reset (DECSTR, http://vt100.net/docs/vt510-rm/DECSTR).
                            reset();
                        } else {
                            unknownSequence(b);
                        }
                        break;
                    case ESC_CSI_QUESTIONMARK:
                        doCsiQuestionMark(b);
                        break;
                    case ESC_CSI_BIGGERTHAN:
                        doCsiBiggerThan(b);
                        break;
                    case ESC_CSI_DOLLAR:
                        boolean originMode = isDecsetInternalBitSet(DECSET_BIT_ORIGIN_MODE);
                        int effectiveTopMargin = originMode ? mTopMargin : 0;
                        int effectiveBottomMargin = originMode ? mBottomMargin : mRows;
                        int effectiveLeftMargin = originMode ? mLeftMargin : 0;
                        int effectiveRightMargin = originMode ? mRightMargin : mColumns;
                        switch (b) {
                            case 'v': // ${CSI}${SRC_TOP}${SRC_LEFT}${SRC_BOTTOM}${SRC_RIGHT}${SRC_PAGE}${DST_TOP}${DST_LEFT}${DST_PAGE}$v"
                                // Copy rectangular area (DECCRA - http://vt100.net/docs/vt510-rm/DECCRA):
                                // "If Pbs is greater than Pts, or Pls is greater than Prs, the terminal ignores DECCRA.
                                // The coordinates of the rectangular area are affected by the setting of origin mode (DECOM).
                                // DECCRA is not affected by the page margins.
                                // The copied text takes on the line attributes of the destination area.
                                // If the value of Pt, Pl, Pb, or Pr exceeds the width or height of the active page, then the value
                                // is treated as the width or height of that page.
                                // If the destination area is partially off the page, then DECCRA clips the off-page data.
                                // DECCRA does not change the active cursor position."
                                int topSource = Math.min(getArg(0, 1, true) - 1 + effectiveTopMargin, mRows);
                                int leftSource = Math.min(getArg(1, 1, true) - 1 + effectiveLeftMargin, mColumns);
                                // Inclusive, so do not subtract one:
                                int bottomSource = Math.min(Math.max(getArg(2, mRows, true) + effectiveTopMargin, topSource), mRows);
                                int rightSource = Math.min(Math.max(getArg(3, mColumns, true) + effectiveLeftMargin, leftSource), mColumns);
                                // int sourcePage = getArg(4, 1, true);
                                int destionationTop = Math.min(getArg(5, 1, true) - 1 + effectiveTopMargin, mRows);
                                int destinationLeft = Math.min(getArg(6, 1, true) - 1 + effectiveLeftMargin, mColumns);
                                // int destinationPage = getArg(7, 1, true);
                                int heightToCopy = Math.min(mRows - destionationTop, bottomSource - topSource);
                                int widthToCopy = Math.min(mColumns - destinationLeft, rightSource - leftSource);
                                mScreen.blockCopy(leftSource, topSource, widthToCopy, heightToCopy, destinationLeft, destionationTop);
                                break;
                            case '{': // ${CSI}${TOP}${LEFT}${BOTTOM}${RIGHT}${"
                                // Selective erase rectangular area (DECSERA - http://www.vt100.net/docs/vt510-rm/DECSERA).
                            case 'x': // ${CSI}${CHAR};${TOP}${LEFT}${BOTTOM}${RIGHT}$x"
                                // Fill rectangular area (DECFRA - http://www.vt100.net/docs/vt510-rm/DECFRA).
                            case 'z': // ${CSI}$${TOP}${LEFT}${BOTTOM}${RIGHT}$z"
                                // Erase rectangular area (DECERA - http://www.vt100.net/docs/vt510-rm/DECERA).
                                boolean erase = b != 'x';
                                boolean selective = b == '{';
                                // Only DECSERA keeps visual attributes, DECERA does not:
                                boolean keepVisualAttributes = erase && selective;
                                int argIndex = 0;
                                int fillChar = erase ? ' ' : getArg(argIndex++, -1, true);
                                // "Pch can be any value from 32 to 126 or from 160 to 255. If Pch is not in this range, then the
                                // terminal ignores the DECFRA command":
                                if ((fillChar >= 32 && fillChar <= 126) || (fillChar >= 160 && fillChar <= 255)) {
                                    // "If the value of Pt, Pl, Pb, or Pr exceeds the width or height of the active page, the value
                                    // is treated as the width or height of that page."
                                    int top = Math.min(getArg(argIndex++, 1, true) + effectiveTopMargin, effectiveBottomMargin + 1);
                                    int left = Math.min(getArg(argIndex++, 1, true) + effectiveLeftMargin, effectiveRightMargin + 1);
                                    int bottom = Math.min(getArg(argIndex++, mRows, true) + effectiveTopMargin, effectiveBottomMargin);
                                    int right = Math.min(getArg(argIndex, mColumns, true) + effectiveLeftMargin, effectiveRightMargin);
                                    long style = getStyle();
                                    for (int row = top - 1; row < bottom; row++)
                                        for (int col = left - 1; col < right; col++)
                                            if (!selective || (TextStyle.decodeEffect(mScreen.getStyleAt(row, col)) & TextStyle.CHARACTER_ATTRIBUTE_PROTECTED) == 0)
                                                mScreen.setChar(col, row, fillChar, keepVisualAttributes ? mScreen.getStyleAt(row, col) : style);
                                }
                                break;
                            case 'r': // "${CSI}${TOP}${LEFT}${BOTTOM}${RIGHT}${ATTRIBUTES}$r"
                                // Change attributes in rectangular area (DECCARA - http://vt100.net/docs/vt510-rm/DECCARA).
                            case 't': // "${CSI}${TOP}${LEFT}${BOTTOM}${RIGHT}${ATTRIBUTES}$t"
                                // Reverse attributes in rectangular area (DECRARA - http://www.vt100.net/docs/vt510-rm/DECRARA).
                                boolean reverse = b == 't';
                                // FIXME: "coordinates of the rectangular area are affected by the setting of origin mode (DECOM)".
                                int top = Math.min(getArg(0, 1, true) - 1, effectiveBottomMargin) + effectiveTopMargin;
                                int left = Math.min(getArg(1, 1, true) - 1, effectiveRightMargin) + effectiveLeftMargin;
                                int bottom = Math.min(getArg(2, mRows, true) + 1, effectiveBottomMargin - 1) + effectiveTopMargin;
                                int right = Math.min(getArg(3, mColumns, true) + 1, effectiveRightMargin - 1) + effectiveLeftMargin;
                                if (mArgIndex >= 4) {
                                    if (mArgIndex >= mArgs.length) mArgIndex = mArgs.length - 1;
                                    for (int i = 4; i <= mArgIndex; i++) {
                                        int bits = 0;
                                        boolean setOrClear = true; // True if setting, false if clearing.
                                        switch (getArg(i, 0, false)) {
                                            case 0: // Attributes off (no bold, no underline, no blink, positive image).
                                                bits = (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE | TextStyle.CHARACTER_ATTRIBUTE_BLINK
                                                    | TextStyle.CHARACTER_ATTRIBUTE_INVERSE);
                                                if (!reverse) setOrClear = false;
                                                break;
                                            case 1: // Bold.
                                                bits = TextStyle.CHARACTER_ATTRIBUTE_BOLD;
                                                break;
                                            case 4: // Underline.
                                                bits = TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE;
                                                break;
                                            case 5: // Blink.
                                                bits = TextStyle.CHARACTER_ATTRIBUTE_BLINK;
                                                break;
                                            case 7: // Negative image.
                                                bits = TextStyle.CHARACTER_ATTRIBUTE_INVERSE;
                                                break;
                                            case 22: // No bold.
                                                bits = TextStyle.CHARACTER_ATTRIBUTE_BOLD;
                                                setOrClear = false;
                                                break;
                                            case 24: // No underline.
                                                bits = TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE;
                                                setOrClear = false;
                                                break;
                                            case 25: // No blink.
                                                bits = TextStyle.CHARACTER_ATTRIBUTE_BLINK;
                                                setOrClear = false;
                                                break;
                                            case 27: // Positive image.
                                                bits = TextStyle.CHARACTER_ATTRIBUTE_INVERSE;
                                                setOrClear = false;
                                                break;
                                        }
                                        if (reverse && !setOrClear) {
                                            // Reverse attributes in rectangular area ignores non-(1,4,5,7) bits.
                                        } else {
                                            mScreen.setOrClearEffect(bits, setOrClear, reverse, isDecsetInternalBitSet(DECSET_BIT_RECTANGULAR_CHANGEATTRIBUTE),
                                                effectiveLeftMargin, effectiveRightMargin, top, left, bottom, right);
                                        }
                                    }
                                } else {
                                    // Do nothing.
                                }
                                break;
                            default:
                                unknownSequence(b);
                        }
                        break;
                    case ESC_CSI_DOUBLE_QUOTE:
                        if (b == 'q') {
                            // http://www.vt100.net/docs/vt510-rm/DECSCA
                            int arg = getArg0(0);
                            if (arg == 0 || arg == 2) {
                                // DECSED and DECSEL can erase characters.
                                mEffect &= ~TextStyle.CHARACTER_ATTRIBUTE_PROTECTED;
                            } else if (arg == 1) {
                                // DECSED and DECSEL cannot erase characters.
                                mEffect |= TextStyle.CHARACTER_ATTRIBUTE_PROTECTED;
                            } else {
                                unknownSequence(b);
                            }
                        } else {
                            unknownSequence(b);
                        }
                        break;
                    case ESC_CSI_SINGLE_QUOTE:
                        if (b == '}') { // Insert Ps Column(s) (default = 1) (DECIC), VT420 and up.
                            int columnsAfterCursor = mRightMargin - mCursorCol;
                            int columnsToInsert = Math.min(getArg0(1), columnsAfterCursor);
                            int columnsToMove = columnsAfterCursor - columnsToInsert;
                            mScreen.blockCopy(mCursorCol, 0, columnsToMove, mRows, mCursorCol + columnsToInsert, 0);
                            blockClear(mCursorCol, 0, columnsToInsert, mRows);
                        } else if (b == '~') { // Delete Ps Column(s) (default = 1) (DECDC), VT420 and up.
                            int columnsAfterCursor = mRightMargin - mCursorCol;
                            int columnsToDelete = Math.min(getArg0(1), columnsAfterCursor);
                            int columnsToMove = columnsAfterCursor - columnsToDelete;
                            mScreen.blockCopy(mCursorCol + columnsToDelete, 0, columnsToMove, mRows, mCursorCol, 0);
                        } else {
                            unknownSequence(b);
                        }
                        break;
                    case ESC_PERCENT:
                        break;
                    case ESC_OSC:
                        receiveOsc(b);
                        break;
                    case ESC_OSC__ESC:
                        receiveOscEsc(b);
                        break;
                    case ESC_DCS:
                        doDcs(b);
                        break;
                    case ESC_CSI_QUESTIONMARK_ARG_DOLLAR:
                        if (b == 'p') {
                            // Request DEC private mode (DECRQM).
                            int mode = getArg0(0);
                            int value;
                            if (mode == 47 || mode == 1047 || mode == 1049) {
                                // This state is carried by mScreen pointer.
                                value = (mScreen == mAltBuffer) ? 1 : 2;
                            } else {
                                int internalBit = mapDecSetBitToInternalBit(mode);
                                if (internalBit != -1) {
                                    value = isDecsetInternalBitSet(internalBit) ? 1 : 2; // 1=set, 2=reset.
                                } else {
                                    Logger.logError(mClient, LOG_TAG, "Got DECRQM for unrecognized private DEC mode=" + mode);
                                    value = 0; // 0=not recognized, 3=permanently set, 4=permanently reset
                                }
                            }
                            answer(String.format(Locale.US, "\033[?%d;%d$y", mode, value));
                        } else {
                            unknownSequence(b);
                        }
                        break;
                    case ESC_CSI_ARGS_SPACE:
                        int arg = getArg0(0);
                        switch (b) {
                            case 'q': // "${CSI}${STYLE} q" - set cursor style (http://www.vt100.net/docs/vt510-rm/DECSCUSR).
                                switch (arg) {
                                    case 0: // Blinking block.
                                    case 1: // Blinking block.
                                    case 2: // Steady block.
                                        mCursorStyle = TERMINAL_CURSOR_STYLE_BLOCK;
                                        break;
                                    case 3: // Blinking underline.
                                    case 4: // Steady underline.
                                        mCursorStyle = TERMINAL_CURSOR_STYLE_UNDERLINE;
                                        break;
                                    case 5: // Blinking bar (xterm addition).
                                    case 6: // Steady bar (xterm addition).
                                        mCursorStyle = TERMINAL_CURSOR_STYLE_BAR;
                                        break;
                                }
                                break;
                            case 't':
                            case 'u':
                                // Set margin-bell volume - ignore.
                                break;
                            default:
                                unknownSequence(b);
                        }
                        break;
                    case ESC_CSI_ARGS_ASTERIX:
                        int attributeChangeExtent = getArg0(0);
                        if (b == 'x' && (attributeChangeExtent >= 0 && attributeChangeExtent <= 2)) {
                            // Select attribute change extent (DECSACE - http://www.vt100.net/docs/vt510-rm/DECSACE).
                            setDecsetinternalBit(DECSET_BIT_RECTANGULAR_CHANGEATTRIBUTE, attributeChangeExtent == 2);
                        } else {
                            unknownSequence(b);
                        }
                        break;
                    default:
                        unknownSequence(b);
                        break;
                }
                if (!mContinueSequence) mEscapeState = ESC_NONE;
                break;
        }
    }



    /**
     * Do {@link #ESC_DCS}. Check its docs for more info.
     */
    private void doDcs(final int b) {
        if (
            // End of DCS if string terminator ST `ESC \` received.
            (ESC_DCS__ESC && b == '\\') ||
            // If sixel continuation after sixel start and a
            // Color Introducer `#`, Graphics Repeat Introducer `!` or Raster Attributes `"`
            // command is received, then process any previous commands, or if end of input
            // with a ST received.
            // If `b` is a Color Introducer `#`, Graphics Repeat Introducer `!` or Raster Attributes `"`
            // command, then it is added to buffer in code below and more input is waited for as
            // further arguments need to be received for its command before it can be processed,
            // which is not until the next command is received.
            // We wait till at least `mTerminalControlArgsMaxLength / 2` commands string has
            // been received. The divide by 2 is done since if near the max length, a new command
            // starts and it does not end before the max length, then `Terminal control args overflow
            // error would occur.
            // If the first command has been fully received, then we run it immediately in case
            // it is the Raster Attributes command containing the "rough" horizontal and vertical
            // size of image, which is used to set the capacity of the `mTerminalControlArgs` buffer
            // and also resize the bitmap, so that memory allocations are avoided if possible.
            // `mTerminalControlArgs.length() > 1` is done so that loop does not engage on first
            // character after `q` and only after first command has been fully received.
            (ESC_DCS__SIXEL && ((b == '#' || b == '!' || b == '"') &&
                ((mTerminalControlArgs.length() >= (mTerminalControlArgsMaxLength / 2)) || (mTerminalControlArgs.length() > 1 && mSixelCommandPartNum == 1))))
        ) {
                String dcs = mTerminalControlArgs.toString();

                // Request Selection or Setting (DECRQSS) `DCS $ q P t ST`.
                // - https://vt100.net/docs/vt510-rm/DECRQSS.html
                if (dcs.startsWith("$q")) {
                    if (dcs.equals("$q\"p")) {
                        // DECSCL, conformance level, http://www.vt100.net/docs/vt510-rm/DECSCL:
                        String csiString = "64;1\"p";
                        mSession.write("\033P1$r" + csiString + "\033\\");
                    } else {
                        finishSequenceAndLogError("Unrecognized DECRQSS string: '" + dcs + "'");
                    }
                } else if (dcs.startsWith("+q")) {
                    // Request Termcap/Terminfo String. The string following the "q" is a list of names encoded in
                    // hexadecimal (2 digits per character) separated by ; which correspond to termcap or terminfo key
                    // names.
                    // Two special features are also recognized, which are not key names: Co for termcap colors (or colors
                    // for terminfo colors), and TN for termcap name (or name for terminfo name).
                    // xterm responds with DCS 1 + r P t ST for valid requests, adding to P t an = , and the value of the
                    // corresponding string that xterm would send, or DCS 0 + r P t ST for invalid requests. The strings are
                    // encoded in hexadecimal (2 digits per character).
                    // Example:
                    // :kr=\EOC: ks=\E[?1h\E=: ku=\EOA: le=^H:mb=\E[5m:md=\E[1m:\
                    // where
                    // kd=down-arrow key
                    // kl=left-arrow key
                    // kr=right-arrow key
                    // ku=up-arrow key
                    // #2=key_shome, "shifted home"
                    // #4=key_sleft, "shift arrow left"
                    // %i=key_sright, "shift arrow right"
                    // *7=key_send, "shifted end"
                    // k1=F1 function key

                    // Example: Request for ku is "ESC P + q 6 b 7 5 ESC \", where 6b7d=ku in hexadecimal.
                    // Xterm response in normal cursor mode:
                    // "<27> P 1 + r 6 b 7 5 = 1 B 5 B 4 1" where 0x1B 0x5B 0x41 = 27 91 65 = ESC [ A
                    // Xterm response in application cursor mode:
                    // "<27> P 1 + r 6 b 7 5 = 1 B 5 B 4 1" where 0x1B 0x4F 0x41 = 27 91 65 = ESC 0 A

                    // #4 is "shift arrow left":
                    // *** Device Control (DCS) for '#4'- 'ESC P + q 23 34 ESC \'
                    // Response: <27> P 1 + r 2 3 3 4 = 1 B 5 B 3 1 3 B 3 2 4 4 <27> \
                    // where 0x1B 0x5B 0x31 0x3B 0x32 0x44 = ESC [ 1 ; 2 D
                    // which we find in: TermKeyListener.java: KEY_MAP.put(KEYMOD_SHIFT | KEYCODE_DPAD_LEFT, "\033[1;2D");

                    // See http://h30097.www3.hp.com/docs/base_doc/DOCUMENTATION/V40G_HTML/MAN/MAN4/0178____.HTM for what to
                    // respond, as well as http://www.freebsd.org/cgi/man.cgi?query=termcap&sektion=5#CAPABILITIES for
                    // the meaning of e.g. "ku", "kd", "kr", "kl"

                    for (String part : dcs.substring(2).split(";")) {
                        if (part.length() % 2 == 0) {
                            StringBuilder transBuffer = new StringBuilder();
                            char c;
                            for (int i = 0; i < part.length(); i += 2) {
                                try {
                                    c = (char) Long.decode("0x" + part.charAt(i) + "" + part.charAt(i + 1)).longValue();
                                } catch (NumberFormatException e) {
                                    Logger.logStackTraceWithMessage(mClient, LOG_TAG, "Invalid device termcap/terminfo encoded name \"" + part + "\"", e);
                                    continue;
                                }
                                transBuffer.append(c);
                            }

                            String trans = transBuffer.toString();
                            String responseValue;
                            switch (trans) {
                                case "Co":
                                case "colors":
                                    responseValue = "256"; // Number of colors.
                                    break;
                                case "TN":
                                case "name":
                                    responseValue = "xterm";
                                    break;
                                default:
                                    responseValue = KeyHandler.getCodeFromTermcap(trans, isDecsetInternalBitSet(DECSET_BIT_APPLICATION_CURSOR_KEYS),
                                        isDecsetInternalBitSet(DECSET_BIT_APPLICATION_KEYPAD));
                                    break;
                            }
                            if (responseValue == null) {
                                switch (trans) {
                                    case "%1": // Help key - ignore
                                    case "&8": // Undo key - ignore.
                                        break;
                                    default:
                                        Logger.logWarn(mClient, LOG_TAG, "Unhandled termcap/terminfo name: '" + trans + "'");
                                }
                                // Respond with invalid request:
                                mSession.write("\033P0+r" + part + "\033\\");
                            } else {
                                StringBuilder hexEncoded = new StringBuilder();
                                for (int j = 0; j < responseValue.length(); j++) {
                                    hexEncoded.append(String.format("%02X", (int) responseValue.charAt(j)));
                                }
                                mSession.write("\033P1+r" + part + "=" + hexEncoded + "\033\\");
                            }
                        } else {
                            Logger.logError(mClient, LOG_TAG, "Invalid device termcap/terminfo name of odd length: " + part);
                        }
                    }
                }
                // If `s..s` or `ST` received from Sixel Device Control String `DCS q s..s ST` or `DCS P1; P2; P3; q s..s ST` command.
                else if (ESC_DCS__SIXEL) {
                    mSixelCommandPartNum++;

                    boolean isValidDcs = processSixelDcs(dcs);

                    if (!isValidDcs) {
                        clearTerminalControlArgs();
                        clearDcsTypeVariables();
                        finishSequence();
                        return;
                    }

                    if (ESC_DCS__ESC && b == '\\') {
                        doSixelEnd();

                        // Clear DCS args buffer and variables and finish sequence.
                    } else {
                        ESC_DCS__ESC = false;

                        // Clear DCS args buffer to receive further new input in empty buffer.
                        clearTerminalControlArgs();

                        // Increase capacity to expected capacity if `Raster Attributes` command
                        // was sent with image width and height, or to default
                        // `SIXEL_ARGS__INITIAL_CAPACITY` set by `startIfSixelDcs()`.
                        if (mSixelArgsCapacity != null) {
                            ensureTerminalControlArgsCapacity(mSixelArgsCapacity);
                        }

                        // If `b` is a Color Introducer `#`, Graphics Repeat Introducer `!` or Raster Attributes `"`
                        // command, then add to buffer and wait for more input as further arguments
                        // need to be received for its command before it can be processed, which is
                        // not until the next command is received.
                        if (!collectTerminalControlArgs(b)) return;

                        return;
                    }
                } else {
                    if (LOG_ESCAPE_SEQUENCES)
                        Logger.logError(mClient, LOG_TAG, "Unrecognized device control string: " + dcs);
                }

                // Clear DCS args buffer and variables and finish sequence.
                clearTerminalControlArgs();
                clearDcsTypeVariables();
                finishSequence();
        } else {
                ESC_DCS__ESC = false;

                if (!collectTerminalControlArgs(b)) return;

                if (ESC_DCS__CHECK_IF_SIXEL && !ESC_DCS__SIXEL) {
                    // Check if `DCS q` or `DCS P1; P2; P3; q` received from Sixel
                    // Device Control String `DCS q s..s ST` or `DCS P1; P2; P3; q s..s ST` command.
                    // If received, then wait for more input after `q`.
                    if (b == 'q') {
                        startIfSixelDcs();
                    } else if (b == ';' || (b >= '0' && b <= '9')) {
                        // Ignore.
                    } else {
                        ESC_DCS__CHECK_IF_SIXEL = false;
                    }
                }
        }
    }

    public void clearDcsTypeVariables() {
        ESC_DCS__ESC = false;
        mIsFastPathDcs = false;

        ESC_DCS__SIXEL = false;
        ESC_DCS__CHECK_IF_SIXEL = true;
        mSixelCommandPartNum = 0;
        mSixelArgsCapacity = null;
        mScreen.sixelClear();
    }



    /**
     * Display the sixel image that has been received.
     *
     * With sixel scrolling (DECSDM reset, the default) the image is drawn at the cursor, scrolls
     * the screen if it extends below it, and the cursor moves to the row below the image, or with
     * DECSET 8452 to the column right of it on its last row. With DECSDM set, the image is drawn at
     * the top left of the screen, is clipped at its bottom, and the cursor does not move.
     */
    private void doSixelEnd() {
        boolean displayMode = isDecsetInternalBitSet(DECSET_BIT_SIXEL_DISPLAY_MODE);
        int[] size = displayMode ?
            mScreen.sixelEnd(0, 0, mCellWidthPixels, mCellHeightPixels, false) :
            mScreen.sixelEnd(mCursorCol, mCursorRow, mCellWidthPixels, mCellHeightPixels, true);
        if (displayMode || size == null) return;

        int scrollLines = size[0];
        if (isDecsetInternalBitSet(DECSET_BIT_SIXEL_CURSOR_RIGHT)) {
            int column = mCursorCol + size[1];
            for (int n = scrollLines - 1; n > 0; n--) doLinefeed();
            setCursorCol(Math.min(column, mColumns - 1));
        } else {
            for (int n = scrollLines; n > 0; n--) doLinefeed();
        }
    }

    private void startIfSixelDcs() {
        int[] sixelDcsSetupArgs = getSixelDcsSetupArgs(mTerminalControlArgs.toString(), 0);
        if (sixelDcsSetupArgs != null) {
            mIsFastPathDcs = true;
            ESC_DCS__SIXEL = true;
            ESC_DCS__CHECK_IF_SIXEL = false;
            mSixelCommandPartNum = 1;

            // Do not actually increase capacity yet, as it will be increased by `doDcs()` after
            // first command has been received, which is checked to see if its a `Raster Attributes`
            // command with image width and height to calculate expected capacity.
            mSixelArgsCapacity = SIXEL_ARGS__INITIAL_CAPACITY;

            // `P2` selects whether the pixels the image does not set are transparent. The pixel
            // aspect ratio `P1` is ignored like most terminals do, since the `Raster Attributes`
            // command that every encoder sends sets it, and `P3` is ignored as by xterm.
            mScreen.sixelStart(100, 100,
                isDecsetInternalBitSet(DECSET_BIT_SIXEL_PRIVATE_COLOR_REGISTERS) ? null : mSixelSharedColorMap,
                sixelDcsSetupArgs[1]);
            clearTerminalControlArgs();
        }
    }

    private int[] getSixelDcsSetupArgs(String dcs, int index) {
        int[] args = {/* `P1=0`/`2:1` */ 0, /* `P2=0` */ 0, /* `P3=0` */ 0};

        if (dcs.charAt(index) == 'q') return args;

        char ch;

        int arg = 0; boolean incArg = false;
        while (index < dcs.length()) {
            ch = dcs.charAt(index);
            if (ch >= '0' && ch <= '9') {
                if (incArg) { arg++; incArg = false; }
                args[arg] = args[arg] * 10 + ch - '0';
                if (args[arg] < 0) { // Overflow.
                    break;
                }
                index++;
            } else if (ch == ';') {
                index++;

                if (arg == 2) {
                    if (index < dcs.length()) {
                        if (dcs.charAt(index) == 'q') {
                            return args;
                        } else {
                            // Must be some other command, so no need to check again.
                            ESC_DCS__CHECK_IF_SIXEL = false;
                        }
                    }
                    break;
                }

                incArg = true;
            } else if (ch == 'q') {
                // If optional parameters `P1`, `P2` or `P3` are not all passed, or
                // a parameter did not end with a `;`, but is followed by `q`.
                return args;
            } else {
                break;
            }
        }

        return null;
    }

    private boolean processSixelDcs(String dcs) {
        int index = 0;

        char ch;
        int repeat = 1;
        int color;
        boolean isValidDcs = true;

        // FIXME: Use `StringUtils.truncateLogStringWithSnippet()` when its added for logging `dcs` input
        //  in errors as it may be truncated from end before index if error length is greater than
        //  `Logger.LOGGER_ENTRY_MAX_SAFE_PAYLOAD`.
        while (index < dcs.length()) {
            ch = dcs.charAt(index);

            if (
                // Sixel data characters in the range of `?` (0x3F) to `~` (0x7E).
                // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.2.1
                (ch >= '?' && ch <= '~')
                // Graphics Carriage Return `$`.
                // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.3.4
                || ch == '$'
                // Graphics New Line `-`.
                // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.3.5
                || ch == '-'
            ) {
                mScreen.sixelReadData(ch, repeat);
                index++;
                repeat = 1;
            }
            // Color Introducer `#`
            // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.3.3
            else if (ch == '#') {
                index++; // Consume '#'.

                color = 0;
                while (index < dcs.length()) {
                    ch = dcs.charAt(index);
                    if (ch >= '0' && ch <= '9') {
                        color = color * 10 + ch - '0';
                        if (color < 0) { // Overflow.
                            Logger.logError(mClient, LOG_TAG, "The sixel color command Pc value overflow at index " + index + " of sixel input: " + dcs);
                            isValidDcs = false;
                            break;
                        }
                        index++;
                    } else {
                        break;
                    }
                }

                if (color > 255) {
                    Logger.logError(mClient, LOG_TAG, "The sixel color command Pc value " + color + " is not between 0-255 at index " + index + " of sixel input: " + dcs);
                    isValidDcs = false;
                    break;
                }

                if (!isValidDcs) {
                    break;
                }

                // Basic Colors `# Pc`
                // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.3.3.1
                if (index == dcs.length() || dcs.charAt(index) != ';') {
                    mScreen.sixelSetColor(color);
                }
                // HLS or RGB Colors `# Pc; Pu; Px; Py; Pz`
                // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.3.3.2
                else if (dcs.charAt(index) == ';') {
                    index++; // Consume ';'.

                    int[] args = {0, 0, 0, 0};
                    int arg = 0; boolean incArg = false;
                    while (index < dcs.length()) {
                        ch = dcs.charAt(index);
                        if (ch >= '0' && ch <= '9') {
                            if (incArg) { arg++; incArg = false; }
                            args[arg] = args[arg] * 10 + ch - '0';
                            if (args[arg] < 0) { // Overflow.
                                String argName = "";
                                switch (arg) { case 0: argName = "Pu"; break; case 1: argName = "pX"; break; case 2: argName = "pY"; break; case 3: argName = "pZ"; break; }
                                Logger.logError(mClient, LOG_TAG, "The sixel non-basic color command " + argName + " value overflow at index " + index + " of sixel input: " + dcs);
                                isValidDcs = false;
                                break;
                            }
                        } else if (ch == ';') {
                            if (arg == 3) { // Pz must not end with a ';'.
                                Logger.logError(mClient, LOG_TAG, "The sixel non-basic color command Pz value " + args[3] + " must not end with a semicolon ';' at index " + index + " of sixel input: " + dcs);
                                isValidDcs = false;
                                break;
                            }

                            incArg = true;
                        } else {
                            break;
                        }
                        index++;
                    }

                    if (!isValidDcs) {
                        break;
                    }

                    for (int i = 0; i < args.length; i++) {
                        if (i == 0) { // Pu must equal 1 or 2.
                            if ((args[i] != 1 && args[i] != 2)) {
                                Logger.logError(mClient, LOG_TAG, "The sixel non-basic color command Pu value " + args[i] + " is not 1 or 2 at index " + index + " of sixel input: " + dcs);
                                isValidDcs = false;
                                break;
                            }
                        } else {
                            int limit = 100;
                            if (args[0] == 1 && i == 1) limit = 360;
                            if (args[i] < 0 || args[i] > limit) {
                                String argName = "";
                                switch (i) { case 1: argName = "pX"; break; case 2: argName = "pY"; break; case 3: argName = "pZ"; break; }
                                Logger.logError(mClient, LOG_TAG, "The sixel non-basic color command " + argName + " value " + args[i] + " is not between 0-" + limit + " at index " + index + " of sixel input: " + dcs);
                                isValidDcs = false;
                                break;
                            }
                        }
                    }

                    if (isValidDcs && arg == 3) { // If complete spec is received and is valid.
                        if (args[0] == 2) {
                            mScreen.sixelSetRGBColor(color, args[1], args[2], args[3]);
                        } else if (args[0] == 1) {
                            mScreen.sixelSetHLSColor(color, args[1], args[2], args[3]);
                        }
                    } else {
                        if (isValidDcs)
                            Logger.logError(mClient, LOG_TAG, "The sixel non-basic color command expected 4 arguments at index " + index + " of sixel input: " + dcs);
                        isValidDcs = false;
                        break;
                    }
                }
            }
            // Graphics Repeat Introducer `! Pn character`.
            // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.3.1
            else if (ch == '!') {
                index++; // Consume '!'.

                repeat = 0;
                while (index < dcs.length()) {
                    ch = dcs.charAt(index);
                    if (ch >= '0' && ch <= '9') {
                        repeat = repeat * 10 + ch - '0';
                        if (repeat < 0) { // Overflow.
                            Logger.logError(mClient, LOG_TAG, "The sixel repeat command Pn value overflow at index " + index + " of sixel input: " + dcs);
                            isValidDcs = false;
                            break;
                        }
                        index++;
                    } else {
                        break;
                    }
                }

                if (repeat > TerminalSixel.SIXEL__MAX_REPEAT) {
                    Logger.logError(mClient, LOG_TAG, "The sixel repeat command Pn value " + repeat + " is greater than max repeat value " +
                        TerminalSixel.SIXEL__MAX_REPEAT + " at index " + index + " of sixel input: " + dcs);
                    mScreen.sixelIgnore();
                    break;
                }

                if (!isValidDcs) {
                    break;
                }
            }
            // Raster Attributes `" Pan; Pad; Ph; Pv`
            // - https://vt100.net/docs/vt3xx-gp/chapter14.html#S14.3.2
            else if (ch == '"') {
                index++; // Consume '"'.

                int[] args = {0, 0, 0, 0};
                int arg = 0; boolean incArg = false;
                while (index < dcs.length()) {
                    ch = dcs.charAt(index);
                    if (ch >= '0' && ch <= '9') {
                        if (incArg) { arg++; incArg = false; }
                        args[arg] = args[arg] * 10 + ch - '0';
                        if (args[arg] < 0) { // Overflow.
                            String argName = "";
                            switch (arg) { case 0: argName = "Pan"; break; case 1: argName = "Pad"; break; case 2: argName = "pH"; break; case 3: argName = "pV"; break; }
                            Logger.logError(mClient, LOG_TAG, "The sixel raster command " + argName + " value overflow at index " + index + " of sixel input: " + dcs);
                            isValidDcs = false;
                            break;
                        }
                    } else if (ch == ';') {
                        if (arg == 3) { // Pv must not end with a ';'.
                            Logger.logError(mClient, LOG_TAG, "The sixel raster command Pv value " + args[3] + " must not end with a semicolon ';' at index " + index + " of sixel input: " + dcs);
                            isValidDcs = false;
                            break;
                        }
                        incArg = true;
                    } else {
                        break;
                    }
                    index++;
                }

                if (isValidDcs && arg >= 1) { // If at least `Pan; Pad` is received and is valid.
                    mScreen.sixelSetRasterAttributes(args[0], args[1], args[2], args[3]);

                    // Raster "rough" horizontal and vertical size of image may be sent at start of
                    // sixel data string, like done by `img2sixel`, so increase sixel commands args
                    // buffer capacity (`mTerminalControlArgs`) and resize sixel bitmap in
                    // `TerminalSixel` at start, instead of having to keep resizing buffer/bitmap
                    // as more sixel data is received, which has a performance hit due to
                    // memory reallocations and copying.
                    int sixelWidth = args[2]; // `Ph`
                    int sixelHeight = args[3]; // `Pv`
                    if (sixelWidth > 0 && sixelHeight > 0) {
                        // 2% extra for sixel commands/parameters in addition to image data.
                        int sixelArgsExpectedLength = (int) (sixelWidth * sixelHeight * 1.02);
                        // If sixel commands are too long, they are divided into parts, and if a
                        // new command starts near `mTerminalControlArgsMaxLength / 2`, it could
                        // contain image data for 1 pixel line of image width, so add that.
                        int sixelArgsPartsExpectedLength = (int) ((((double) mTerminalControlArgsMaxLength / 2) + sixelWidth) * 1.02);
                        int sixelArgsExpectedCapacity = Math.min(sixelArgsPartsExpectedLength, sixelArgsExpectedLength);
                        if (sixelArgsExpectedCapacity > SIXEL_ARGS__INITIAL_CAPACITY) {
                            mSixelArgsCapacity = sixelArgsExpectedCapacity;
                        }

                        mScreen.sixelResize(sixelWidth, sixelHeight);
                    }
                } else {
                    if (isValidDcs)
                        Logger.logError(mClient, LOG_TAG, "The sixel raster command expected 2 to 4 arguments at index " + index + " of sixel input: " + dcs);
                    isValidDcs = false;
                    break;
                }
            }
            else if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\f' || ch == '\r') {
                index++;
            } else {
                // Invalid character.
                Logger.logError(mClient, LOG_TAG, "Invalid character '" + ch + "' (" + (byte) ch + ") at index " + index + " of sixel input: " + dcs);
                isValidDcs = false;
                break;
            }
        }
        
        return isValidDcs;
    }



    private int nextTabStop(int numTabs) {
        for (int i = mCursorCol + 1; i < mColumns; i++)
            if (mTabStop[i] && --numTabs == 0) return Math.min(i, mRightMargin);
        return mRightMargin - 1;
    }

    /**
     * Process byte while in the {@link #ESC_CSI_UNSUPPORTED_PARAMETER_BYTE} or
     * {@link #ESC_CSI_UNSUPPORTED_INTERMEDIATE_BYTE} escape state.
     *
     * Parse unsupported parameter, intermediate and final bytes but ignore them.
     *
     * > For Control Sequence Introducer, ... the ESC [ is followed by
     * > - any number (including none) of "parameter bytes" in the range 0x30–0x3F (ASCII 0–9:;<=>?),
     * > - then by any number of "intermediate bytes" in the range 0x20–0x2F (ASCII space and !"#$%&'()*+,-./),
     * > - then finally by a single "final byte" in the range 0x40–0x7E (ASCII @A–Z[\]^_`a–z{|}~).
     *
     * - https://en.wikipedia.org/wiki/ANSI_escape_code#Control_Sequence_Introducer_commands
     * - https://invisible-island.net/xterm/ecma-48-parameter-format.html#section5.4
     */
    private void doCsiUnsupportedParameterOrIntermediateByte(int b) {
        if (mEscapeState == ESC_CSI_UNSUPPORTED_PARAMETER_BYTE && b >= 0x30 && b <= 0x3F) {
            // Supported `0–9:;>?` or unsupported `<=` parameter byte after an
            // initial unsupported parameter byte in `doCsi()`, or a sequential parameter byte.
            continueSequence(ESC_CSI_UNSUPPORTED_PARAMETER_BYTE);
        } else if (b >= 0x20 && b <= 0x2F) {
            // Optional intermediate byte `!"#$%&'()*+,-./` after parameter or intermediate byte.
            continueSequence(ESC_CSI_UNSUPPORTED_INTERMEDIATE_BYTE);
        } else if (b >= 0x40 && b <= 0x7E) {
            // Final byte `@A–Z[\]^_`a–z{|}~` after parameter or intermediate byte.
            // Calling `unknownSequence()` would log an error with only a final byte, so ignore it for now.
            finishSequence();
        } else {
            unknownSequence(b);
        }
    }

    /** Process byte while in the {@link #ESC_CSI_QUESTIONMARK} escape state. */
    private void doCsiQuestionMark(int b) {
        switch (b) {
            case 'J': // Selective erase in display (DECSED) - http://www.vt100.net/docs/vt510-rm/DECSED.
            case 'K': // Selective erase in line (DECSEL) - http://vt100.net/docs/vt510-rm/DECSEL.
                mAboutToAutoWrap = false;
                int fillChar = ' ';
                int startCol = -1;
                int startRow = -1;
                int endCol = -1;
                int endRow = -1;
                boolean justRow = (b == 'K');
                switch (getArg0(0)) {
                    case 0: // Erase from the active position to the end, inclusive (default).
                        startCol = mCursorCol;
                        startRow = mCursorRow;
                        endCol = mColumns;
                        endRow = justRow ? (mCursorRow + 1) : mRows;
                        break;
                    case 1: // Erase from start to the active position, inclusive.
                        startCol = 0;
                        startRow = justRow ? mCursorRow : 0;
                        endCol = mCursorCol + 1;
                        endRow = mCursorRow + 1;
                        break;
                    case 2: // Erase all of the display/line.
                        startCol = 0;
                        startRow = justRow ? mCursorRow : 0;
                        endCol = mColumns;
                        endRow = justRow ? (mCursorRow + 1) : mRows;
                        break;
                    default:
                        unknownSequence(b);
                        break;
                }
                long style = getStyle();
                for (int row = startRow; row < endRow; row++) {
                    for (int col = startCol; col < endCol; col++) {
                        if ((TextStyle.decodeEffect(mScreen.getStyleAt(row, col)) & TextStyle.CHARACTER_ATTRIBUTE_PROTECTED) == 0)
                            mScreen.setChar(col, row, fillChar, style);
                    }
                }
                break;
            case 'h':
            case 'l':
                if (mArgIndex >= mArgs.length) mArgIndex = mArgs.length - 1;
                for (int i = 0; i <= mArgIndex; i++)
                    doDecSetOrReset(b == 'h', mArgs[i]);
                break;
            case 'n': // Device Status Report (DSR, DEC-specific).
                switch (getArg0(-1)) {
                    case 6:
                        // Extended Cursor Position (DECXCPR - http://www.vt100.net/docs/vt510-rm/DECXCPR). Page=1.
                        mSession.write(String.format(Locale.US, "\033[?%d;%d;1R", mCursorRow + 1, mCursorCol + 1));
                        break;
                    default:
                        finishSequence();
                        return;
                }
                break;
            case 'S': // XTSMGRAPHICS: query Sixel graphics attributes.
                doCsiXtsmGraphics();
                break;
            case 'r':
            case 's':
                if (mArgIndex >= mArgs.length) mArgIndex = mArgs.length - 1;
                for (int i = 0; i <= mArgIndex; i++) {
                    int externalBit = mArgs[i];
                    int internalBit = mapDecSetBitToInternalBit(externalBit);
                    if (internalBit == -1) {
                        Logger.logWarn(mClient, LOG_TAG, "Ignoring request to save/recall decset bit=" + externalBit);
                    } else {
                        if (b == 's') {
                            mSavedDecSetFlags |= internalBit;
                        } else {
                            doDecSetOrReset((mSavedDecSetFlags & internalBit) != 0, externalBit);
                        }
                    }
                }
                break;
            case '$':
                continueSequence(ESC_CSI_QUESTIONMARK_ARG_DOLLAR);
                return;
            default:
                parseArg(b);
        }
    }

    /** Respond to XTSMGRAPHICS queries for the Sixel support exposed by this emulator. */
    private void doCsiXtsmGraphics() {
        int item = getArg(0, -1, false);
        int action = getArg(1, -1, false);
        int status = 0;
        String value;

        if (item == 1 && (action == 1 || action == 4)) {
            value = Integer.toString(TerminalSixel.SIXEL__COLOR_MAP_SIZE);
        } else if (item == 1 && action == 2) {
            // Reset the color registers that images share to their initial colors.
            TerminalSixel.resetColorMap(mSixelSharedColorMap);
            value = Integer.toString(TerminalSixel.SIXEL__COLOR_MAP_SIZE);
        } else if (item == 1 && action == 3) {
            status = 3;
            value = "0";
        } else if (item == 2 && action == 1) {
            value = ((long) mColumns * mCellWidthPixels) + ";" + ((long) mRows * mCellHeightPixels);
        } else if (item == 2 && action == 4) {
            // This emulator has no separately configured maximum graphics geometry.
            value = "0;0";
        } else if (item == 2 && (action == 2 || action == 3)) {
            status = 3;
            value = "0;0";
        } else if (item != 1 && item != 2) {
            status = 1;
            value = "0";
        } else {
            status = 2;
            value = item == 1 ? "0" : "0;0";
        }

        mSession.write("\033[?" + Math.max(item, 0) + ";" + status + ";" + value + "S");
    }

    public void doDecSetOrReset(boolean setting, int externalBit) {
        int internalBit = mapDecSetBitToInternalBit(externalBit);
        if (internalBit != -1) {
            setDecsetinternalBit(internalBit, setting);
        }
        switch (externalBit) {
            case 1: // Application Cursor Keys (DECCKM).
                break;
            case 3: // Set: 132 column mode (. Reset: 80 column mode. ANSI name: DECCOLM.
                // We don't actually set/reset 132 cols, but we do want the side effects
                // (FIXME: Should only do this if the 95 DECSET bit (DECNCSM) is set, and if changing value?):
                // Sets the left, right, top and bottom scrolling margins to their default positions, which is important for
                // the "reset" utility to really reset the terminal:
                mLeftMargin = mTopMargin = 0;
                mBottomMargin = mRows;
                mRightMargin = mColumns;
                // "DECCOLM resets vertical split screen mode (DECLRMM) to unavailable":
                setDecsetinternalBit(DECSET_BIT_LEFTRIGHT_MARGIN_MODE, false);
                // "Erases all data in page memory":
                blockClear(0, 0, mColumns, mRows);
                setCursorRowCol(0, 0);
                break;
            case 4: // DECSCLM-Scrolling Mode. Ignore.
                break;
            case 5: // Reverse video. No action.
                break;
            case 6: // Set: Origin Mode. Reset: Normal Cursor Mode. Ansi name: DECOM.
                if (setting) setCursorPosition(0, 0);
                break;
            case 7: // Wrap-around bit, not specific action.
            case 8: // Auto-repeat Keys (DECARM). Do not implement.
            case 9: // X10 mouse reporting - outdated. Do not implement.
            case 12: // Control cursor blinking - ignore.
            case 25: // Hide/show cursor - no action needed, renderer will check with shouldCursorBeVisible().
                if (mClient != null)
                    mClient.onTerminalCursorStateChange(setting);
                break;
            case 40: // Allow 80 => 132 Mode, ignore.
            case 45: // TODO: Reverse wrap-around. Implement???
            case 66: // Application keypad (DECNKM).
                break;
            case 69: // Left and right margin mode (DECLRMM).
                if (!setting) {
                    mLeftMargin = 0;
                    mRightMargin = mColumns;
                }
                break;
            case 1000:
            case 1001:
            case 1002:
            case 1003:
            case 1004:
            case 1005: // UTF-8 mouse mode, ignore.
            case 1006: // SGR Mouse Mode
            case 1015:
            case 1034: // Interpret "meta" key, sets eighth bit.
                break;
            case 1048: // Set: Save cursor as in DECSC. Reset: Restore cursor as in DECRC.
                if (setting)
                    saveCursor();
                else
                    restoreCursor();
                break;
            case 47:
            case 1047:
            case 1049: {
                // Set: Save cursor as in DECSC and use Alternate Screen Buffer, clearing it first.
                // Reset: Use Normal Screen Buffer and restore cursor as in DECRC.
                TerminalBuffer newScreen = setting ? mAltBuffer : mMainBuffer;
                if (newScreen != mScreen) {
                    boolean resized = !(newScreen.mColumns == mColumns && newScreen.mScreenRows == mRows);
                    if (setting) saveCursor();
                    mScreen = newScreen;
                    // A link that is open on one screen does not continue on the other one.
                    mCurrentHyperlink = null;
                    // A tmux client that ends, even without detaching cleanly, leaves the alternate screen.
                    if (!setting && mTmuxWindowsReported) {
                        mTmuxWindowsReported = false;
                        mSession.onTmuxWindowsReport(null);
                    }
                    if (!setting) {
                        int col = mSavedStateMain.mSavedCursorCol;
                        int row = mSavedStateMain.mSavedCursorRow;
                        restoreCursor();
                        if (resized) {
                            // Restore cursor position _not_ clipped to current screen (let resizeScreen() handle that):
                            mCursorCol = col;
                            mCursorRow = row;
                        }
                    }
                    // Check if buffer size needs to be updated:
                    if (resized) resizeScreen();
                    // Clear new screen if alt buffer:
                    if (newScreen == mAltBuffer)
                        newScreen.blockSet(0, 0, mColumns, mRows, ' ', getStyle());
                }
                break;
            }
            case 2004:
                // Bracketed paste mode - setting bit is enough.
                break;
            case 80: // Sixel display mode (DECSDM) - setting bit is enough.
            case 1070: // Private sixel color registers - setting bit is enough.
            case 8452: // Sixel cursor to the right of the image - setting bit is enough.
                break;
            case 2026:
                if (!setting) {
                    mSyncOutputStartNs = 0L;
                } else if (mSyncOutputStartNs == 0L) {
                    mSyncOutputStartNs = System.nanoTime();
                }
                break;
            default:
                unknownParameter(externalBit);
                break;
        }
    }

    /** The name and version {@link #doCsiBiggerThan(int)} reports for XTVERSION, check {@link #setXtVersion(String)}. */
    private static volatile String sXtVersion = "TermuxPP";

    /**
     * Set the name and version reported for XTVERSION (`CSI > q`), like `TermuxPP(0.119.0)`. tmux
     * shows it as `client_termtype`, and programs inside tmux use that to tell what the terminal
     * outside can do, for example kitty graphics with Unicode placeholders.
     */
    public static void setXtVersion(String xtVersion) {
        if (xtVersion != null && !xtVersion.isEmpty()) sXtVersion = xtVersion;
    }

    /** Until when ({@link System#nanoTime()}) questions about the terminal stay without an answer; 0 for never. */
    private long mQuietUntilNs;

    /**
     * Leave questions about the terminal (device attributes, version, modes, window size) unanswered for
     * {@code ms}. For output that was held back: whoever asked has stopped waiting, and tmux passes an answer that
     * comes late to the program in its pane, as typed text.
     */
    public void ignoreQuestionsFor(long ms) {
        mQuietUntilNs = System.nanoTime() + ms * 1_000_000L;
    }

    /** Answer a question about the terminal, check {@link #ignoreQuestionsFor(long)}. */
    private void answer(String text) {
        if (!isQuiet()) mSession.write(text);
    }

    private boolean isQuiet() {
        if (mQuietUntilNs != 0L && System.nanoTime() - mQuietUntilNs >= 0L) mQuietUntilNs = 0L;
        return mQuietUntilNs != 0L;
    }

    private void doCsiBiggerThan(int b) {
        switch (b) {
            case 'q': // "${CSI}>q" or "${CSI}>0q". XTVERSION: report the terminal's name and version.
                if (getArg0(0) == 0) answer("\033P>|" + sXtVersion + "\033\\");
                break;
            case 'c': // "${CSI}>c" or "${CSI}>c". Secondary Device Attributes (DA2).
                // Originally this was used for the terminal to respond with "identification code, firmware version level,
                // and hardware options" (http://vt100.net/docs/vt510-rm/DA2), with the first "41" meaning the VT420
                // terminal type. This is not used anymore, but the second version level field has been changed by xterm
                // to mean it's release number ("patch numbers" listed at http://invisible-island.net/xterm/xterm.log.html),
                // and some applications use it as a feature check:
                // * tmux used to have a "xterm won't reach version 500 for a while so set that as the upper limit" check,
                // and then check "xterm_version > 270" if rectangular area operations such as DECCRA could be used.
                // * vim checks xterm version number >140 for "Request termcap/terminfo string" functionality >276 for SGR
                // mouse report.
                // The third number is a keyboard identifier not used nowadays.
                answer("\033[>41;320;0c");
                break;
            case 'm':
                // https://bugs.launchpad.net/gnome-terminal/+bug/96676/comments/25
                // Depending on the first number parameter, this can set one of the xterm resources
                // modifyKeyboard, modifyCursorKeys, modifyFunctionKeys and modifyOtherKeys.
                // http://invisible-island.net/xterm/manpage/xterm.html#RESOURCES

                // * modifyKeyboard (parameter=1):
                // Normally xterm makes a special case regarding modifiers (shift, control, etc.) to handle special keyboard
                // layouts (legacy and vt220). This is done to provide compatible keyboards for DEC VT220 and related
                // terminals that implement user-defined keys (UDK).
                // The bits of the resource value selectively enable modification of the given category when these keyboards
                // are selected. The default is "0":
                // (0) The legacy/vt220 keyboards interpret only the Control-modifier when constructing numbered
                // function-keys. Other special keys are not modified.
                // (1) allows modification of the numeric keypad
                // (2) allows modification of the editing keypad
                // (4) allows modification of function-keys, overrides use of Shift-modifier for UDK.
                // (8) allows modification of other special keys

                // * modifyCursorKeys (parameter=2):
                // Tells how to handle the special case where Control-, Shift-, Alt- or Meta-modifiers are used to add a
                // parameter to the escape sequence returned by a cursor-key. The default is "2".
                // - Set it to -1 to disable it.
                // - Set it to 0 to use the old/obsolete behavior.
                // - Set it to 1 to prefix modified sequences with CSI.
                // - Set it to 2 to force the modifier to be the second parameter if it would otherwise be the first.
                // - Set it to 3 to mark the sequence with a ">" to hint that it is private.

                // * modifyFunctionKeys (parameter=3):
                // Tells how to handle the special case where Control-, Shift-, Alt- or Meta-modifiers are used to add a
                // parameter to the escape sequence returned by a (numbered) function-
                // key. The default is "2". The resource values are similar to modifyCursorKeys:
                // Set it to -1 to permit the user to use shift- and control-modifiers to construct function-key strings
                // using the normal encoding scheme.
                // - Set it to 0 to use the old/obsolete behavior.
                // - Set it to 1 to prefix modified sequences with CSI.
                // - Set it to 2 to force the modifier to be the second parameter if it would otherwise be the first.
                // - Set it to 3 to mark the sequence with a ">" to hint that it is private.
                // If modifyFunctionKeys is zero, xterm uses Control- and Shift-modifiers to allow the user to construct
                // numbered function-keys beyond the set provided by the keyboard:
                // (Control) adds the value given by the ctrlFKeys resource.
                // (Shift) adds twice the value given by the ctrlFKeys resource.
                // (Control/Shift) adds three times the value given by the ctrlFKeys resource.
                //
                // As a special case, legacy (when oldFunctionKeys is true) or vt220 (when sunKeyboard is true)
                // keyboards interpret only the Control-modifier when constructing numbered function-keys.
                // This is done to provide compatible keyboards for DEC VT220 and related terminals that
                // implement user-defined keys (UDK).

                // * modifyOtherKeys (parameter=4):
                // Like modifyCursorKeys, tells xterm to construct an escape sequence for other keys (such as "2") when
                // modified by Control-, Alt- or Meta-modifiers. This feature does not apply to function keys and
                // well-defined keys such as ESC or the control keys. The default is "0".
                // (0) disables this feature.
                // (1) enables this feature for keys except for those with well-known behavior, e.g., Tab, Backarrow and
                // some special control character cases, e.g., Control-Space to make a NUL.
                // (2) enables this feature for keys including the exceptions listed.
                Logger.logError(mClient, LOG_TAG, "(ignored) CSI > MODIFY RESOURCE: " + getArg0(-1) + " to " + getArg1(-1));
                break;
            default:
                parseArg(b);
                break;
        }
    }

    private void startEscapeSequence() {
        mEscapeState = ESC;
        mArgIndex = 0;
        Arrays.fill(mArgs, -1);
        mArgsSubParamsBitSet = 0;
    }

    private void doLinefeed() {
        boolean belowScrollingRegion = mCursorRow >= mBottomMargin;
        int newCursorRow = mCursorRow + 1;
        if (belowScrollingRegion) {
            // Move down (but not scroll) as long as we are above the last row.
            if (mCursorRow != mRows - 1) {
                setCursorRow(newCursorRow);
            }
        } else {
            if (newCursorRow == mBottomMargin) {
                scrollDownOneLine();
                newCursorRow = mBottomMargin - 1;
            }
            setCursorRow(newCursorRow);
        }
    }

    private void continueSequence(int state) {
        mEscapeState = state;
        mContinueSequence = true;
    }

    private void doEscPound(int b) {
        switch (b) {
            case '8': // Esc # 8 - DEC screen alignment test - fill screen with E's.
                mScreen.blockSet(0, 0, mColumns, mRows, 'E', getStyle());
                break;
            default:
                unknownSequence(b);
                break;
        }
    }

    /** Encountering a character in the {@link #ESC} state. */
    private void doEsc(int b) {
        switch (b) {
            case '#':
                continueSequence(ESC_POUND);
                break;
            case '(':
                continueSequence(ESC_SELECT_LEFT_PAREN);
                break;
            case ')':
                continueSequence(ESC_SELECT_RIGHT_PAREN);
                break;
            case '6': // Back index (http://www.vt100.net/docs/vt510-rm/DECBI). Move left, insert blank column if start.
                if (mCursorCol > mLeftMargin) {
                    mCursorCol--;
                } else {
                    int rows = mBottomMargin - mTopMargin;
                    mScreen.blockCopy(mLeftMargin, mTopMargin, mRightMargin - mLeftMargin - 1, rows, mLeftMargin + 1, mTopMargin);
                    mScreen.blockSet(mLeftMargin, mTopMargin, 1, rows, ' ', TextStyle.encode(mForeColor, mBackColor, 0));
                }
                break;
            case '7': // DECSC save cursor - http://www.vt100.net/docs/vt510-rm/DECSC
                saveCursor();
                break;
            case '8': // DECRC restore cursor - http://www.vt100.net/docs/vt510-rm/DECRC
                restoreCursor();
                break;
            case '9': // Forward Index (http://www.vt100.net/docs/vt510-rm/DECFI). Move right, insert blank column if end.
                if (mCursorCol < mRightMargin - 1) {
                    mCursorCol++;
                } else {
                    int rows = mBottomMargin - mTopMargin;
                    mScreen.blockCopy(mLeftMargin + 1, mTopMargin, mRightMargin - mLeftMargin - 1, rows, mLeftMargin, mTopMargin);
                    mScreen.blockSet(mRightMargin - 1, mTopMargin, 1, rows, ' ', TextStyle.encode(mForeColor, mBackColor, 0));
                }
                break;
            case 'c': // RIS - Reset to Initial State (http://vt100.net/docs/vt510-rm/RIS).
                reset();
                mMainBuffer.clearTranscript();
                blockClear(0, 0, mColumns, mRows);
                setCursorPosition(0, 0);
                break;
            case 'D': // INDEX
                doLinefeed();
                break;
            case 'E': // Next line (http://www.vt100.net/docs/vt510-rm/NEL).
                setCursorCol(isDecsetInternalBitSet(DECSET_BIT_ORIGIN_MODE) ? mLeftMargin : 0);
                doLinefeed();
                break;
            case 'F': // Cursor to lower-left corner of screen
                setCursorRowCol(0, mBottomMargin - 1);
                break;
            case 'H': // Tab set
                mTabStop[mCursorCol] = true;
                break;
            case 'M': // "${ESC}M" - reverse index (RI).
                // http://www.vt100.net/docs/vt100-ug/chapter3.html: "Move the active position to the same horizontal
                // position on the preceding line. If the active position is at the top margin, a scroll down is performed".
                if (mCursorRow <= mTopMargin) {
                    mScreen.blockCopy(mLeftMargin, mTopMargin, mRightMargin - mLeftMargin, mBottomMargin - (mTopMargin + 1), mLeftMargin, mTopMargin + 1);
                    blockClear(mLeftMargin, mTopMargin, mRightMargin - mLeftMargin);
                } else {
                    mCursorRow--;
                }
                break;
            case 'N': // SS2, ignore.
            case '0': // SS3, ignore.
                break;
            case 'P': // Device control string
                clearTerminalControlArgs();
                clearDcsTypeVariables();
                continueSequence(ESC_DCS);
                break;
            case '[':
                continueSequence(ESC_CSI);
                break;
            case '=': // DECKPAM
                setDecsetinternalBit(DECSET_BIT_APPLICATION_KEYPAD, true);
                break;
            case ']': // OSC
                clearTerminalControlArgs();
                clearOscTypeVariables();
                continueSequence(ESC_OSC);
                break;
            case '>': // DECKPNM
                setDecsetinternalBit(DECSET_BIT_APPLICATION_KEYPAD, false);
                break;
            case '_': // APC - Application Program Command.
                clearTerminalControlArgs();
                clearApcTypeVariables();
                continueSequence(ESC_APC);
                break;
            default:
                unknownSequence(b);
                break;
        }
    }

    /** DECSC save cursor - http://www.vt100.net/docs/vt510-rm/DECSC . See {@link #restoreCursor()}. */
    private void saveCursor() {
        SavedScreenState state = (mScreen == mMainBuffer) ? mSavedStateMain : mSavedStateAlt;
        state.mSavedCursorRow = mCursorRow;
        state.mSavedCursorCol = mCursorCol;
        state.mSavedEffect = mEffect;
        state.mSavedForeColor = mForeColor;
        state.mSavedBackColor = mBackColor;
        state.mSavedUnderlineColor = mUnderlineColor;
        state.mSavedDecFlags = mCurrentDecSetFlags;
        state.mUseLineDrawingG0 = mUseLineDrawingG0;
        state.mUseLineDrawingG1 = mUseLineDrawingG1;
        state.mUseLineDrawingUsesG0 = mUseLineDrawingUsesG0;
    }

    /** DECRS restore cursor - http://www.vt100.net/docs/vt510-rm/DECRC. See {@link #saveCursor()}. */
    private void restoreCursor() {
        SavedScreenState state = (mScreen == mMainBuffer) ? mSavedStateMain : mSavedStateAlt;
        setCursorRowCol(state.mSavedCursorRow, state.mSavedCursorCol);
        mEffect = state.mSavedEffect;
        mForeColor = state.mSavedForeColor;
        mBackColor = state.mSavedBackColor;
        mUnderlineColor = state.mSavedUnderlineColor;
        int mask = (DECSET_BIT_AUTOWRAP | DECSET_BIT_ORIGIN_MODE);
        mCurrentDecSetFlags = (mCurrentDecSetFlags & ~mask) | (state.mSavedDecFlags & mask);
        mUseLineDrawingG0 = state.mUseLineDrawingG0;
        mUseLineDrawingG1 = state.mUseLineDrawingG1;
        mUseLineDrawingUsesG0 = state.mUseLineDrawingUsesG0;
    }

    /** Following a CSI - Control Sequence Introducer, "\033[". {@link #ESC_CSI}. */
    private void doCsi(int b) {
        switch (b) {
            case '!':
                continueSequence(ESC_CSI_EXCLAMATION);
                break;
            case '"':
                continueSequence(ESC_CSI_DOUBLE_QUOTE);
                break;
            case '\'':
                continueSequence(ESC_CSI_SINGLE_QUOTE);
                break;
            case '$':
                continueSequence(ESC_CSI_DOLLAR);
                break;
            case '*':
                continueSequence(ESC_CSI_ARGS_ASTERIX);
                break;
            case '@': {
                // "CSI{n}@" - Insert ${n} space characters (ICH) - http://www.vt100.net/docs/vt510-rm/ICH.
                mAboutToAutoWrap = false;
                int columnsAfterCursor = mColumns - mCursorCol;
                int spacesToInsert = Math.min(getArg0(1), columnsAfterCursor);
                int charsToMove = columnsAfterCursor - spacesToInsert;
                mScreen.blockCopy(mCursorCol, mCursorRow, charsToMove, 1, mCursorCol + spacesToInsert, mCursorRow);
                blockClear(mCursorCol, mCursorRow, spacesToInsert);
            }
            break;
            case 'A': // "CSI${n}A" - Cursor up (CUU) ${n} rows.
                setCursorRow(Math.max(0, mCursorRow - getArg0(1)));
                break;
            case 'B': // "CSI${n}B" - Cursor down (CUD) ${n} rows.
                setCursorRow(Math.min(mRows - 1, mCursorRow + getArg0(1)));
                break;
            case 'C': // "CSI${n}C" - Cursor forward (CUF).
            case 'a': // "CSI${n}a" - Horizontal position relative (HPR). From ISO-6428/ECMA-48.
                setCursorCol(Math.min(mRightMargin - 1, mCursorCol + getArg0(1)));
                break;
            case 'D': // "CSI${n}D" - Cursor backward (CUB) ${n} columns.
                setCursorCol(Math.max(mLeftMargin, mCursorCol - getArg0(1)));
                break;
            case 'E': // "CSI{n}E - Cursor Next Line (CNL). From ISO-6428/ECMA-48.
                setCursorPosition(0, mCursorRow + getArg0(1));
                break;
            case 'F': // "CSI{n}F - Cursor Previous Line (CPL). From ISO-6428/ECMA-48.
                setCursorPosition(0, mCursorRow - getArg0(1));
                break;
            case 'G': // "CSI${n}G" - Cursor horizontal absolute (CHA) to column ${n}.
                setCursorCol(Math.min(Math.max(1, getArg0(1)), mColumns) - 1);
                break;
            case 'H': // "${CSI}${ROW};${COLUMN}H" - Cursor position (CUP).
            case 'f': // "${CSI}${ROW};${COLUMN}f" - Horizontal and Vertical Position (HVP).
                setCursorPosition(getArg1(1) - 1, getArg0(1) - 1);
                break;
            case 'I': // Cursor Horizontal Forward Tabulation (CHT). Move the active position n tabs forward.
                setCursorCol(nextTabStop(getArg0(1)));
                break;
            case 'J': // "${CSI}${0,1,2,3}J" - Erase in Display (ED)
                // ED ignores the scrolling margins.
                switch (getArg0(0)) {
                    case 0: // Erase from the active position to the end of the screen, inclusive (default).
                        blockClear(mCursorCol, mCursorRow, mColumns - mCursorCol);
                        blockClear(0, mCursorRow + 1, mColumns, mRows - (mCursorRow + 1));
                        break;
                    case 1: // Erase from start of the screen to the active position, inclusive.
                        blockClear(0, 0, mColumns, mCursorRow);
                        blockClear(0, mCursorRow, mCursorCol + 1);
                        break;
                    case 2: // Erase all of the display - all lines are erased, changed to single-width, and the cursor does not
                        // move..
                        blockClear(0, 0, mColumns, mRows);
                        break;
                    case 3: // Delete all lines saved in the scrollback buffer (xterm etc)
                        mMainBuffer.clearTranscript();
                        break;
                    default:
                        unknownSequence(b);
                        return;
                }
                mAboutToAutoWrap = false;
                break;
            case 'K': // "CSI{n}K" - Erase in line (EL).
                switch (getArg0(0)) {
                    case 0: // Erase from the cursor to the end of the line, inclusive (default)
                        blockClear(mCursorCol, mCursorRow, mColumns - mCursorCol);
                        break;
                    case 1: // Erase from the start of the screen to the cursor, inclusive.
                        blockClear(0, mCursorRow, mCursorCol + 1);
                        break;
                    case 2: // Erase all of the line.
                        blockClear(0, mCursorRow, mColumns);
                        break;
                    default:
                        unknownSequence(b);
                        return;
                }
                mAboutToAutoWrap = false;
                break;
            case 'L': // "${CSI}{N}L" - insert ${N} lines (IL).
            {
                int linesAfterCursor = mBottomMargin - mCursorRow;
                int linesToInsert = Math.min(getArg0(1), linesAfterCursor);
                int linesToMove = linesAfterCursor - linesToInsert;
                mScreen.blockCopy(0, mCursorRow, mColumns, linesToMove, 0, mCursorRow + linesToInsert);
                blockClear(0, mCursorRow, mColumns, linesToInsert);
            }
            break;
            case 'M': // "${CSI}${N}M" - delete N lines (DL).
            {
                mAboutToAutoWrap = false;
                int linesAfterCursor = mBottomMargin - mCursorRow;
                int linesToDelete = Math.min(getArg0(1), linesAfterCursor);
                int linesToMove = linesAfterCursor - linesToDelete;
                mScreen.blockCopy(0, mCursorRow + linesToDelete, mColumns, linesToMove, 0, mCursorRow);
                blockClear(0, mCursorRow + linesToMove, mColumns, linesToDelete);
            }
            break;
            case 'P': // "${CSI}{N}P" - delete ${N} characters (DCH).
            {
                // http://www.vt100.net/docs/vt510-rm/DCH: "If ${N} is greater than the number of characters between the
                // cursor and the right margin, then DCH only deletes the remaining characters.
                // As characters are deleted, the remaining characters between the cursor and right margin move to the left.
                // Character attributes move with the characters. The terminal adds blank spaces with no visual character
                // attributes at the right margin. DCH has no effect outside the scrolling margins."
                mAboutToAutoWrap = false;
                int cellsAfterCursor = mColumns - mCursorCol;
                int cellsToDelete = Math.min(getArg0(1), cellsAfterCursor);
                int cellsToMove = cellsAfterCursor - cellsToDelete;
                mScreen.blockCopy(mCursorCol + cellsToDelete, mCursorRow, cellsToMove, 1, mCursorCol, mCursorRow);
                blockClear(mCursorCol + cellsToMove, mCursorRow, cellsToDelete);
            }
            break;
            case 'S': { // "${CSI}${N}S" - scroll up ${N} lines (default = 1) (SU).
                final int linesToScroll = getArg0(1);
                for (int i = 0; i < linesToScroll; i++)
                    scrollDownOneLine();
                break;
            }
            case 'T':
                if (mArgIndex == 0) {
                    // "${CSI}${N}T" - Scroll down N lines (default = 1) (SD).
                    // http://vt100.net/docs/vt510-rm/SD: "N is the number of lines to move the user window up in page
                    // memory. N new lines appear at the top of the display. N old lines disappear at the bottom of the
                    // display. You cannot pan past the top margin of the current page".
                    final int linesToScrollArg = getArg0(1);
                    final int linesBetweenTopAndBottomMargins = mBottomMargin - mTopMargin;
                    final int linesToScroll = Math.min(linesBetweenTopAndBottomMargins, linesToScrollArg);
                    mScreen.blockCopy(mLeftMargin, mTopMargin, mRightMargin - mLeftMargin, linesBetweenTopAndBottomMargins - linesToScroll, mLeftMargin, mTopMargin + linesToScroll);
                    blockClear(mLeftMargin, mTopMargin, mRightMargin - mLeftMargin, linesToScroll);
                } else {
                    // "${CSI}${func};${startx};${starty};${firstrow};${lastrow}T" - initiate highlight mouse tracking.
                    unimplementedSequence(b);
                }
                break;
            case 'X': // "${CSI}${N}X" - Erase ${N:=1} character(s) (ECH). FIXME: Clears character attributes?
                mAboutToAutoWrap = false;
                mScreen.blockSet(mCursorCol, mCursorRow, Math.min(getArg0(1), mColumns - mCursorCol), 1, ' ', getStyle());
                break;
            case 'Z': // Cursor Backward Tabulation (CBT). Move the active position n tabs backward.
                int numberOfTabs = getArg0(1);
                int newCol = mLeftMargin;
                for (int i = mCursorCol - 1; i >= 0; i--)
                    if (mTabStop[i]) {
                        if (--numberOfTabs == 0) {
                            newCol = Math.max(i, mLeftMargin);
                            break;
                        }
                    }
                mCursorCol = newCol;
                break;
            case '?': // Esc [ ? -- start of a private parameter byte
                continueSequence(ESC_CSI_QUESTIONMARK);
                break;
            case '>': // "Esc [ >" -- start of a private parameter byte
                continueSequence(ESC_CSI_BIGGERTHAN);
                break;
            case '<': // "Esc [ <" -- start of a private parameter byte
            case '=': // "Esc [ =" -- start of a private parameter byte
                continueSequence(ESC_CSI_UNSUPPORTED_PARAMETER_BYTE);
                break;
            case '`': // Horizontal position absolute (HPA - http://www.vt100.net/docs/vt510-rm/HPA).
                setCursorColRespectingOriginMode(getArg0(1) - 1);
                break;
            case 'b': // Repeat the preceding graphic character Ps times (REP).
                if (mLastEmittedCodePoint == -1) break;
                final int numRepeat = getArg0(1);
                for (int i = 0; i < numRepeat; i++) emitCodePoint(mLastEmittedCodePoint);
                break;
            case 'c': // Primary Device Attributes (http://www.vt100.net/docs/vt510-rm/DA1) if argument is missing or zero.
                // The important part that may still be used by some (tmux stores this value but does not currently use it)
                // is the first response parameter identifying the terminal service class, where we send 64 for "vt420".
                // This is followed by a list of attributes which is probably unused by applications. Send like xterm.
                if (getArg0(0) == 0) answer("\033[?64;1;2;4;6;9;15;18;21;22c");
                break;
            case 'd': // ESC [ Pn d - Vert Position Absolute
                setCursorRow(Math.min(Math.max(1, getArg0(1)), mRows) - 1);
                break;
            case 'e': // Vertical Position Relative (VPR). From ISO-6429 (ECMA-48).
                setCursorPosition(mCursorCol, mCursorRow + getArg0(1));
                break;
            // case 'f': "${CSI}${ROW};${COLUMN}f" - Horizontal and Vertical Position (HVP). Grouped with case 'H'.
            case 'g': // Clear tab stop
                switch (getArg0(0)) {
                    case 0:
                        mTabStop[mCursorCol] = false;
                        break;
                    case 3:
                        for (int i = 0; i < mColumns; i++) {
                            mTabStop[i] = false;
                        }
                        break;
                    default:
                        // Specified to have no effect.
                        break;
                }
                break;
            case 'h': // Set Mode
                doSetMode(true);
                break;
            case 'l': // Reset Mode
                doSetMode(false);
                break;
            case 'm': // Esc [ Pn m - character attributes. (can have up to 16 numerical arguments)
                selectGraphicRendition();
                break;
            case 'n': // Esc [ Pn n - ECMA-48 Status Report Commands
                // sendDeviceAttributes()
                switch (getArg0(0)) {
                    case 5: // Device status report (DSR):
                        // Answer is ESC [ 0 n (Terminal OK).
                        byte[] dsr = {(byte) 27, (byte) '[', (byte) '0', (byte) 'n'};
                        mSession.write(dsr, 0, dsr.length);
                        break;
                    case 6: // Cursor position report (CPR):
                        // Answer is ESC [ y ; x R, where x,y is
                        // the cursor location.
                        mSession.write(String.format(Locale.US, "\033[%d;%dR", mCursorRow + 1, mCursorCol + 1));
                        break;
                    default:
                        break;
                }
                break;
            case 'r': // "CSI${top};${bottom}r" - set top and bottom Margins (DECSTBM).
            {
                // https://vt100.net/docs/vt510-rm/DECSTBM.html
                // The top margin defaults to 1, the bottom margin defaults to mRows.
                // The escape sequence numbers top 1..23, but we number top 0..22.
                // The escape sequence numbers bottom 2..24, and so do we (because we use a zero based numbering
                // scheme, but we store the first line below the bottom-most scrolling line.
                // As a result, we adjust the top line by -1, but we leave the bottom line alone.
                // Also require that top + 2 <= bottom.
                mTopMargin = Math.max(0, Math.min(getArg0(1) - 1, mRows - 2));
                mBottomMargin = Math.max(mTopMargin + 2, Math.min(getArg1(mRows), mRows));

                // DECSTBM moves the cursor to column 1, line 1 of the page respecting origin mode.
                setCursorPosition(0, 0);
            }
            break;
            case 's':
                if (isDecsetInternalBitSet(DECSET_BIT_LEFTRIGHT_MARGIN_MODE)) {
                    // Set left and right margins (DECSLRM - http://www.vt100.net/docs/vt510-rm/DECSLRM).
                    mLeftMargin = Math.min(getArg0(1) - 1, mColumns - 2);
                    mRightMargin = Math.max(mLeftMargin + 1, Math.min(getArg1(mColumns), mColumns));
                    // DECSLRM moves the cursor to column 1, line 1 of the page.
                    setCursorPosition(0, 0);
                } else {
                    // Save cursor (ANSI.SYS), available only when DECLRMM is disabled.
                    saveCursor();
                }
                break;
            case 't': // Window manipulation (from dtterm, as well as extensions)
                switch (getArg0(0)) {
                    case 11: // Report xterm window state. If the xterm window is open (non-iconified), it returns CSI 1 t .
                        mSession.write("\033[1t");
                        break;
                    case 13: // Report xterm window position. Result is CSI 3 ; x ; y t
                        mSession.write("\033[3;0;0t");
                        break;
                    case 14: // Report xterm window in pixels. Result is CSI 4 ; height ; width t
                        answer(String.format(Locale.US, "\033[4;%d;%dt", mRows * mCellHeightPixels, mColumns * mCellWidthPixels));
                        break;
                    case 16: // Report xterm character cell size in pixels. Result is CSI 6 ; height ; width t
                        answer(String.format(Locale.US, "\033[6;%d;%dt", mCellHeightPixels, mCellWidthPixels));
                        break;
                    case 18: // Report the size of the text area in characters. Result is CSI 8 ; height ; width t
                        answer(String.format(Locale.US, "\033[8;%d;%dt", mRows, mColumns));
                        break;
                    case 19: // Report the size of the screen in characters. Result is CSI 9 ; height ; width t
                        // We report the same size as the view, since it's the view really isn't resizable from the shell.
                        answer(String.format(Locale.US, "\033[9;%d;%dt", mRows, mColumns));
                        break;
                    case 20: // Report xterm windows icon label. Result is OSC L label ST. Disabled due to security concerns:
                        mSession.write("\033]LIconLabel\033\\");
                        break;
                    case 21: // Report xterm windows title. Result is OSC l label ST. Disabled due to security concerns:
                        mSession.write("\033]l\033\\");
                        break;
                    case 22:
                        // 22;0 -> Save xterm icon and window title on stack.
                        // 22;1 -> Save xterm icon title on stack.
                        // 22;2 -> Save xterm window title on stack.
                        mTitleStack.push(mTitle);
                        if (mTitleStack.size() > 20) {
                            // Limit size
                            mTitleStack.remove(0);
                        }
                        break;
                    case 23: // Like 22 above but restore from stack.
                        if (!mTitleStack.isEmpty()) setTitle(mTitleStack.pop());
                        break;
                    default:
                        // Ignore window manipulation.
                        break;
                }
                break;
            case 'u': // Restore cursor (ANSI.SYS).
                restoreCursor();
                break;
            case ' ':
                continueSequence(ESC_CSI_ARGS_SPACE);
                break;
            default:
                parseArg(b);
                break;
        }
    }

    /** Select Graphic Rendition (SGR) - see http://en.wikipedia.org/wiki/ANSI_escape_code#graphics. */
    private void selectGraphicRendition() {
        if (mArgIndex >= mArgs.length) mArgIndex = mArgs.length - 1;
        for (int i = 0; i <= mArgIndex; i++) {
            // Skip leading sub parameters:
            if ((mArgsSubParamsBitSet & (1 << i)) != 0) {
                continue;
            }

            int code = getArg(i, 0, false);
            if (code < 0) {
                if (mArgIndex > 0) {
                    continue;
                } else {
                    code = 0;
                }
            }
            if (code == 0) { // reset
                mForeColor = TextStyle.COLOR_INDEX_FOREGROUND;
                mBackColor = TextStyle.COLOR_INDEX_BACKGROUND;
                mUnderlineColor = TextStyle.COLOR_INDEX_FOREGROUND;
                mEffect = 0;
            } else if (code == 1) {
                mEffect |= TextStyle.CHARACTER_ATTRIBUTE_BOLD;
            } else if (code == 2) {
                mEffect |= TextStyle.CHARACTER_ATTRIBUTE_DIM;
            } else if (code == 3) {
                mEffect |= TextStyle.CHARACTER_ATTRIBUTE_ITALIC;
            } else if (code == 4) {
                if (i + 1 <= mArgIndex && ((mArgsSubParamsBitSet & (1 << (i + 1))) != 0)) {
                    // Sub parameter, see https://sw.kovidgoyal.net/kitty/underlines/
                    i++;
                    if (mArgs[i] == 0) {
                        // No underline.
                        mEffect &= ~TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE;
                    } else {
                        // Different variations of underlines: https://sw.kovidgoyal.net/kitty/underlines/
                        mEffect |= TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE;
                    }
                } else {
                    mEffect |= TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE;
                }
            } else if (code == 5) {
                mEffect |= TextStyle.CHARACTER_ATTRIBUTE_BLINK;
            } else if (code == 7) {
                mEffect |= TextStyle.CHARACTER_ATTRIBUTE_INVERSE;
            } else if (code == 8) {
                mEffect |= TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE;
            } else if (code == 9) {
                mEffect |= TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH;
            } else if (code == 10) {
                // Exit alt charset (TERM=linux) - ignore.
            } else if (code == 11) {
                // Enter alt charset (TERM=linux) - ignore.
            } else if (code == 22) { // Normal color or intensity, neither bright, bold nor faint.
                mEffect &= ~(TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_DIM);
            } else if (code == 23) { // not italic, but rarely used as such; clears standout with TERM=screen
                mEffect &= ~TextStyle.CHARACTER_ATTRIBUTE_ITALIC;
            } else if (code == 24) { // underline: none
                mEffect &= ~TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE;
            } else if (code == 25) { // blink: none
                mEffect &= ~TextStyle.CHARACTER_ATTRIBUTE_BLINK;
            } else if (code == 27) { // image: positive
                mEffect &= ~TextStyle.CHARACTER_ATTRIBUTE_INVERSE;
            } else if (code == 28) {
                mEffect &= ~TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE;
            } else if (code == 29) {
                mEffect &= ~TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH;
            } else if (code >= 30 && code <= 37) {
                mForeColor = code - 30;
            } else if (code == 38 || code == 48 || code == 58) {
                // Extended set foreground(38)/background(48)/underline(58) color.
                // This is followed by either "2;$R;$G;$B" to set a 24-bit color or
                // "5;$INDEX" to set an indexed color.
                if (i + 2 > mArgIndex) continue;
                int firstArg = mArgs[i + 1];
                if (firstArg == 2) {
                    if (i + 4 > mArgIndex) {
                        Logger.logWarn(mClient, LOG_TAG, "Too few CSI" + code + ";2 RGB arguments");
                    } else {
                        int red = getArg(i + 2, 0, false);
                        int green = getArg(i + 3, 0, false);
                        int blue = getArg(i + 4, 0, false);

                        if (red < 0 || green < 0 || blue < 0 || red > 255 || green > 255 || blue > 255) {
                            finishSequenceAndLogError("Invalid RGB: " + red + "," + green + "," + blue);
                        } else {
                            int argbColor = 0xff_00_00_00 | (red << 16) | (green << 8) | blue;
                            switch (code) {
                                case 38: mForeColor = argbColor; break;
                                case 48: mBackColor = argbColor; break;
                                case 58: mUnderlineColor = argbColor; break;
                            }
                        }
                        i += 4; // "2;P_r;P_g;P_r"
                    }
                } else if (firstArg == 5) {
                    int color = getArg(i + 2, 0, false);
                    i += 2; // "5;P_s"
                    if (color >= 0 && color < TextStyle.NUM_INDEXED_COLORS) {
                        switch (code) {
                            case 38: mForeColor = color; break;
                            case 48: mBackColor = color; break;
                            case 58: mUnderlineColor = color; break;
                        }
                    } else {
                        if (LOG_ESCAPE_SEQUENCES) Logger.logWarn(mClient, LOG_TAG, "Invalid color index: " + color);
                    }
                } else {
                    finishSequenceAndLogError("Invalid ISO-8613-3 SGR first argument: " + firstArg);
                }
            } else if (code == 39) { // Set default foreground color.
                mForeColor = TextStyle.COLOR_INDEX_FOREGROUND;
            } else if (code >= 40 && code <= 47) { // Set background color.
                mBackColor = code - 40;
            } else if (code == 49) { // Set default background color.
                mBackColor = TextStyle.COLOR_INDEX_BACKGROUND;
            } else if (code == 59) { // Set default underline color.
                mUnderlineColor = TextStyle.COLOR_INDEX_FOREGROUND;
            } else if (code >= 90 && code <= 97) { // Bright foreground colors (aixterm codes).
                mForeColor = code - 90 + 8;
            } else if (code >= 100 && code <= 107) { // Bright background color (aixterm codes).
                mBackColor = code - 100 + 8;
            } else {
                if (LOG_ESCAPE_SEQUENCES)
                    Logger.logWarn(mClient, LOG_TAG, String.format("SGR unknown code %d", code));
            }
        }
    }



    /**
     * Receive {@link #ESC_APC}. Check its docs for more info.
     */
    private void receiveApc(final int b) {
        switch (b) {
            case 27: // Escape.
                continueSequence(ESC_APC__ESC);
                break;
            default:
                // The `base64` encoded image data of a kitty graphics command is decoded as it is
                // received instead of being collected in the args buffer first, so that a client
                // that sends an entire image with a single command is supported.
                if (mKittyGraphicsPayload != null) {
                    mKittyGraphicsPayload.readImageChar((char) b);
                    continueSequence(ESC_APC);
                    return;
                }

                if (mApcType == APC_TYPE__DISCARD) {
                    continueSequence(ESC_APC);
                    return;
                }

                if (!collectTerminalControlArgs(b)) {
                    abortApc();
                    return;
                }

                if (mApcType == APC_TYPE__NONE) {
                    setApcTypeVariables();
                }

                if (mApcType == APC_TYPE__KITTY_GRAPHICS) {
                    if (b == ';') {
                        startApcKittyGraphicsPayload();
                    } else if (mTerminalControlArgs.length() >= KITTY_GRAPHICS_CONTROL_DATA__MAX_LENGTH) {
                        Logger.logError(mClient, LOG_TAG, "Discarding kitty graphics command with" +
                            " control data longer than max length " + KITTY_GRAPHICS_CONTROL_DATA__MAX_LENGTH);
                        mKittyImage = null;
                        mApcType = APC_TYPE__DISCARD;
                        clearTerminalControlArgs();
                    }
                }
                break;
        }
    }

    /**
     * Receive {@link #ESC_APC__ESC}. Check its docs for more info.
     */
    private void receiveApcEsc(final int b) {
        switch (b) {
            case '\\':
                doApc();
                clearApcTypeVariables();
                break;
            default:
                // The ESC character was not followed by a \, so it and the current character are
                // part of the command data.
                if (mKittyGraphicsPayload != null) {
                    mKittyGraphicsPayload.readImageChar((char) 27);
                    mKittyGraphicsPayload.readImageChar((char) b);
                    continueSequence(ESC_APC);
                    break;
                }

                if (mApcType == APC_TYPE__DISCARD) {
                    continueSequence(ESC_APC);
                    break;
                }

                // Insert the ESC and the current character in arg buffer.
                if (!collectTerminalControlArgs(27)) {
                    abortApc();
                    return;
                }
                if (!collectTerminalControlArgs(b)) {
                    abortApc();
                    return;
                }
                continueSequence(ESC_APC);
                break;
        }
    }

    /**
     * Abort an {@link #ESC_APC} command whose args could not be collected, like if the args buffer
     * overflowed. The command will not be processed, and the data received for any kitty graphics
     * image being transmitted with multiple commands is incomplete and must be dropped.
     */
    private void abortApc() {
        mKittyImage = null;
        clearApcTypeVariables();
    }

    /**
     * Start receiving the `base64` encoded image data of a kitty graphics command, which is called
     * as soon as the `;` that ends its control data has been received, so that the image data can be
     * decoded as it is received instead of being collected in {@link #mTerminalControlArgs} first.
     */
    private void startApcKittyGraphicsPayload() {
        KittyImage kittyImage = resolveApcKittyGraphicsCommand();

        // The control data has been read, and the image data is not stored in the args buffer, so it
        // is no longer needed for this command.
        clearTerminalControlArgs();

        if (!kittyImage.isFailed()) {
            kittyImage.startImage();
        }

        // The image data is still passed to the command if it has already failed, so that it is
        // discarded instead of being printed on the terminal as text.
        mKittyGraphicsPayload = kittyImage;
    }

    /**
     * Read the control data of a kitty graphics command from {@link #mTerminalControlArgs} and get
     * the {@link KittyImage} to process the command with, which is the {@link #mKittyImage} that is
     * still being received if the command is a continuation chunk for it.
     *
     * @return Returns the {@link KittyImage} for the command, which will have
     * {@link KittyImage#getErrorCode()} set if the control data was not valid.
     */
    private KittyImage resolveApcKittyGraphicsCommand() {
        KittyImage kittyImage = new KittyImage(mClient);

        // The `mTerminalControlArgs` contains `G<control data>[;]`.
        if (kittyImage.readControlData(mTerminalControlArgs, /* `G` */ 1) < 0) {
            // The control data is not valid, so an image that is still being received cannot be
            // continued by this command either.
            mKittyImage = null;
            return kittyImage;
        }

        // Feature queries are observational and must not interrupt a chunked image upload.
        if (kittyImage.isFeatureQuery()) return kittyImage;

        // As per the protocol, a continuation chunk of an image being received with multiple
        // commands only passes the `m` and `q` keys, so a command that passes the `a` key is a new
        // command, even if the previous image was not received completely. The exception is
        // `a=f`, whose continuation chunks must pass `a=f` again.
        if (mKittyImage != null) {
            boolean frameContinuation = kittyImage.getAction() == KittyImage.ACTION__FRAME &&
                mKittyImage.getAction() == KittyImage.ACTION__FRAME;
            if (kittyImage.hasAction() && !frameContinuation) {
                Logger.logWarn(mClient, LOG_TAG, "A new kitty graphics command received while an image was still being received");
                mKittyImage = null;
            } else {
                mKittyImage.readContinuationControlData(kittyImage);
                kittyImage = mKittyImage;
            }
        }

        return kittyImage;
    }

    /**
     * Set {@link #ESC_APC} type variables. The type of an `APC` command is defined by the first
     * code point received after the `APC` escape sequence.
     */
    void setApcTypeVariables() {
        if (mApcType != APC_TYPE__NONE) return;
        if (mTerminalControlArgs.length() < 1) return;

        if (mTerminalControlArgs.charAt(0) == 'G') {
            // Only the control data of a kitty graphics command is stored in the args buffer, since
            // its image data is decoded as it is received, so only a small capacity is required.
            mApcType = APC_TYPE__KITTY_GRAPHICS;
            ensureTerminalControlArgsCapacity(KITTY_GRAPHICS_CONTROL_DATA__INITIAL_CAPACITY);
        } else {
            mApcType = APC_TYPE__UNSUPPORTED;
        }
    }

    /**
     * Clear {@link #ESC_APC} type variables.
     *
     * The {@link #mKittyImage} is not cleared as sequential APC commands will be received for an
     * image transmitted with multiple commands, and the variable is required to be set until the
     * final command for it is received.
     */
    public void clearApcTypeVariables() {
        mApcType = APC_TYPE__NONE;
        mKittyGraphicsPayload = null;
    }

    /**
     * Do {@link #ESC_APC}. Check its docs for more info.
     */
    private void doApc() {
        if (mKittyGraphicsPayload != null) {
            // The image data of the command has already been received and decoded.
            doApcKittyGraphics(mKittyGraphicsPayload);
        } else if (mApcType == APC_TYPE__KITTY_GRAPHICS) {
            // A command without any image data, like `a=p` and `a=d`.
            KittyImage kittyImage = resolveApcKittyGraphicsCommand();
            if (!kittyImage.isFailed()) {
                kittyImage.startImage();
            }
            doApcKittyGraphics(kittyImage);
        } else {
            // All other APC commands are silently ignored, like xterm does.
            if (LOG_ESCAPE_SEQUENCES)
                Logger.logWarn(mClient, LOG_TAG, "Ignoring unsupported APC command");
        }

        // Free image data from memory held in apc command arguments as it is no longer needed.
        clearTerminalControlArgs();

        finishSequence();
    }



    /**
     * Do a kitty graphics protocol `APC _ G <control data> [; <payload>] ST` command.
     *
     * The following is supported:
     * - The `a=t` (transmit), `a=T` (transmit and display), `a=p` (put), `a=q` (query, also feature
     *   queries with the `e` key), `a=d` (delete), `a=f` (animation frame), `a=a` (animation
     *   control) and `a=c` (compose frames) actions.
     * - The `t=d` (direct) transmission medium, `o=z` (`zlib`) compressed data, and the `f=100`
     *   (`PNG`), `f=24` (`RGB`) and `f=32` (`RGBA`) formats.
     * - `m=1`/`m=0` chunked transmission, `q=` quiet levels, `i=` image ids, `I=` image numbers
     *   (commands act on the newest image with a number) and `p=` placement ids: a placement with
     *   the image id and placement id of an existing one replaces it.
     * - `c=`/`r=` cells, the `x`, `y`, `w`, `h` source rectangle, the `X`, `Y` pixel offset in the
     *   first cell, `z=` z-index and `C=1` to leave the cursor where it is.
     * - Virtual placements for Unicode placeholders (`U=1`), with the placement id in the
     *   underline color of the placeholder cells.
     * - Relative placements (`P`, `Q`, `H`, `V`), also relative to a virtual placement. They are
     *   placed again next to their parent when it is replaced, and deleted with it.
     * - All the delete modes of the `d` key, where the uppercase ones free the image data once
     *   nothing references it any more.
     *
     * The `t=f`, `t=t` and `t=s` transmission mediums, which read the image data from a file or
     * shared memory, are not supported and result in an `ENOTSUP` error response: reading
     * arbitrary files that the terminal has access to on behalf of a client is a security concern.
     *
     * Placements are drawn into the cells of the screen when they are created, except the
     * relative placements that descend from a virtual placement: those are {@link
     * KittyFloatingPlacement}s, which the renderer positions next to the placeholders each time it
     * draws the screen, so that they follow the placeholders when they move.
     *
     * The image data of a command is decoded as it is received by {@link KittyImage#readImageChar(char)}
     * instead of being collected in {@link #mTerminalControlArgs} first, so a client may send an
     * entire image with a single command instead of splitting it into the chunks of at most `4096`
     * bytes the protocol recommends. Unknown keys are ignored.
     *
     * - https://sw.kovidgoyal.net/kitty/graphics-protocol/
     */
    private void doApcKittyGraphics(KittyImage kittyImage) {
        if (kittyImage.isFailed()) {
            if (!kittyImage.isFeatureQuery()) mKittyImage = null;
            respondToKittyGraphicsCommand(kittyImage);
            return;
        }

        // Wait for the remaining chunks of the image before processing the command. No response is
        // sent until the final chunk has been received.
        if (kittyImage.hasMoreChunks() && !kittyImage.isFeatureQuery()) {
            mKittyImage = kittyImage;
            return;
        }

        if (!kittyImage.isFeatureQuery()) mKittyImage = null;

        switch (kittyImage.getAction()) {
            case KittyImage.ACTION__QUERY:
                doKittyGraphicsQuery(kittyImage);
                break;
            case KittyImage.ACTION__TRANSMIT:
            case KittyImage.ACTION__TRANSMIT_AND_DISPLAY:
                doKittyGraphicsTransmit(kittyImage);
                break;
            case KittyImage.ACTION__PUT:
                doKittyGraphicsPut(kittyImage);
                break;
            case KittyImage.ACTION__DELETE:
                doKittyGraphicsDelete(kittyImage);
                break;
            case KittyImage.ACTION__FRAME:
                doKittyGraphicsFrame(kittyImage);
                break;
            case KittyImage.ACTION__ANIMATE:
                doKittyGraphicsAnimate(kittyImage);
                break;
            case KittyImage.ACTION__COMPOSE:
                doKittyGraphicsCompose(kittyImage);
                break;
            default:
                kittyImage.setStateFailed(KittyImage.ERROR__ENOTSUP, "unsupported action");
                break;
        }

        respondToKittyGraphicsCommand(kittyImage);
    }

    /**
     * Do a kitty graphics `a=q` command.
     *
     * The command is used by clients to detect whether the terminal supports the protocol, and the
     * image data passed with it must be validated but must not be stored or displayed.
     */
    private void doKittyGraphicsQuery(KittyImage kittyImage) {
        if (kittyImage.isFeatureQuery()) {
            kittyImage.finishImage();
            return;
        }
        // The transmission medium, image format and compression have already been validated while
        // reading the control data, so only the image data itself is left to validate. The image
        // data of the `f=100` (`PNG`) format is not decoded into a bitmap for a query, since that
        // would be an expensive operation for data that is going to be discarded.
        kittyImage.finishImage();
    }

    /** Do a kitty graphics `a=t` or `a=T` command. */
    private void doKittyGraphicsTransmit(KittyImage kittyImage) {
        long imageId = kittyImage.getImageId();
        long imageNumber = kittyImage.getImageNumber();
        if (imageId != KittyImage.IMAGE_ID__NONE && imageNumber != KittyImage.IMAGE_NUMBER__NONE) {
            kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "cannot specify both image id and image number");
            return;
        }

        if (!kittyImage.finishImage()) return;

        if (imageId == KittyImage.IMAGE_ID__NONE && imageNumber != KittyImage.IMAGE_NUMBER__NONE) {
            imageId = allocateKittyImageId();
            kittyImage.setImageId(imageId);
        }

        byte[] decoded = kittyImage.getDecodedImage();
        int pixelWidth = kittyImage.getPixelWidth();
        int pixelHeight = kittyImage.getPixelHeight();
        if (kittyImage.getFormat() == KittyImage.FORMAT__PNG) {
            int[] pngDims = KittyImage.parsePngDimensions(decoded);
            if (pngDims != null) {
                pixelWidth = pngDims[0];
                pixelHeight = pngDims[1];
            }
        }
        // A virtual placement draws the image itself, not a copy scaled to its cells.
        if (pixelWidth > 0 && pixelHeight > 0 && !TerminalBitmap.canDraw(pixelWidth, pixelHeight)) {
            kittyImage.setStateFailed(KittyImage.ERROR__ENOSPC, "image of " + pixelWidth + "x" + pixelHeight +
                " pixels is too large to be drawn");
            return;
        }
        KittyStoredImage storedImage = new KittyStoredImage(kittyImage.getFormat(),
            decoded, pixelWidth, pixelHeight, imageNumber);

        // The image is only stored if it can be referenced by an image id with an `a=p` command later.
        if (imageId != KittyImage.IMAGE_ID__NONE) {
            storeKittyImage(imageId, storedImage);
        }

        if (kittyImage.getAction() == KittyImage.ACTION__TRANSMIT_AND_DISPLAY) {
            placeKittyImage(kittyImage, storedImage);
        }
    }

    /**
     * Do a kitty graphics `a=p` command to display an image that was already transmitted with an
     * `a=t` or `a=T` command without transmitting the image data again.
     */
    private void doKittyGraphicsPut(KittyImage kittyImage) {
        long imageId = kittyImage.getImageId();
        long imageNumber = kittyImage.getImageNumber();
        if (imageId != KittyImage.IMAGE_ID__NONE && imageNumber != KittyImage.IMAGE_NUMBER__NONE) {
            kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "cannot specify both image id and image number");
            return;
        }

        KittyStoredImage storedImage = null;
        if (imageId != KittyImage.IMAGE_ID__NONE) {
            storedImage = mKittyImages.get(imageId);
        } else if (imageNumber != KittyImage.IMAGE_NUMBER__NONE) {
            // A command that refers to an image by its number acts on the newest image with it.
            long matchedId = findNewestKittyImageIdByNumber(imageNumber);
            if (matchedId != KittyImage.IMAGE_ID__NONE) {
                storedImage = mKittyImages.get(matchedId);
                kittyImage.setImageId(matchedId);
            }
        } else {
            kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "missing image id");
            return;
        }

        if (storedImage == null) {
            kittyImage.setStateFailed(KittyImage.ERROR__ENOENT, "no image transmitted for image id");
            return;
        }

        placeKittyImage(kittyImage, storedImage);
    }

    /**
     * Display a kitty graphics image at the cursor position as a placement of its image id.
     *
     * A placement with the image id and a placement id of a placement that exists replaces it, and
     * the relative placements that descend from it are placed again next to its new position. A
     * relative placement (`P`, `Q`, `H` and `V` keys) is placed relative to the top left cell of
     * its parent, which may be a virtual placement shown by Unicode placeholders, and never moves
     * the cursor.
     */
    private void placeKittyImage(KittyImage kittyImage, KittyStoredImage storedImage) {
        // The source rectangle is validated against the dimensions the image was transmitted with if
        // they are known, so that a client gets an error response instead of the wrong part of the
        // image being displayed.
        if (!kittyImage.validateSourceRectangle(storedImage.mPixelWidth, storedImage.mPixelHeight)) {
            return;
        }

        long imageId = kittyImage.getImageId();
        long placementId = kittyImage.getPlacementId();
        long parentImageId = kittyImage.getParentImageId();
        long parentPlacementId = kittyImage.getParentPlacementId();

        if (kittyImage.isUnicodePlaceholder()) {
            if (imageId == KittyImage.IMAGE_ID__NONE) {
                kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "virtual placement requires image id");
                return;
            }
            if (parentImageId != KittyImage.IMAGE_ID__NONE) {
                kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "virtual placement cannot be a relative placement");
                return;
            }
            String key = imageId + ":" + placementId;
            mKittyVirtualPlacements.put(key, new KittyVirtualPlacement(
                imageId, placementId, storedImage.mImageNumber,
                kittyImage.getColumns(), kittyImage.getRows(),
                kittyImage.getSourceX(), kittyImage.getSourceY(),
                kittyImage.getSourceWidth(), kittyImage.getSourceHeight(),
                kittyImage.getWidthPixels(mCellWidthPixels), kittyImage.getHeightPixels(mCellHeightPixels),
                kittyImage.shouldPreserveAspectRatio(),
                kittyImage.getZIndex(), (int) kittyImage.getOffsetX(), (int) kittyImage.getOffsetY()
            ));
            return;
        }

        int placeCol = mCursorCol;
        int placeRow = mCursorRow;
        boolean floating = false;
        if (parentImageId != KittyImage.IMAGE_ID__NONE) {
            if (!checkKittyParentChain(kittyImage)) return;
            int[] parentOrigin = mScreen.findKittyPlacementOrigin(parentImageId, parentPlacementId);
            if (parentOrigin == null) {
                // The parent is a virtual placement, or descends from one, so the placement is
                // positioned by the Unicode placeholders whenever the screen is drawn.
                floating = getKittyVirtualPlacement(parentImageId, parentPlacementId) != null ||
                    findKittyFloatingPlacement(parentImageId, parentPlacementId) != null;
                if (!floating) {
                    kittyImage.setStateFailed(KittyImage.ERROR__ENOPARENT, "parent placement not found");
                    return;
                }
            } else {
                placeRow = parentOrigin[0] + kittyImage.getParentOffsetRows();
                placeCol = parentOrigin[1] + kittyImage.getParentOffsetCols();
            }
        }

        // A placement with the same image id and placement id replaces the existing one, and its
        // relative placements follow it to its new position.
        List<KittyImage> descendants = null;
        if (imageId != KittyImage.IMAGE_ID__NONE && placementId != KittyImage.PLACEMENT_ID__NONE) {
            descendants = collectKittyRelativeDescendants(imageId, placementId);
            deleteKittyImagePlacementsEverywhere(imageId, placementId);
            removeKittyFloatingPlacements(imageId, placementId);
        }

        if (floating) {
            String key = placementId != KittyImage.PLACEMENT_ID__NONE ? imageId + ":" + placementId :
                imageId + ":0#" + mNextKittyFloatingPlacementKey++;
            mKittyFloatingPlacements.put(key, new KittyFloatingPlacement(kittyImage, storedImage.mImageNumber,
                mCellWidthPixels, mCellHeightPixels));
            // The relative placements of a placement that this one replaced follow it too.
            if (descendants != null) {
                for (KittyImage descendant : descendants) {
                    KittyStoredImage descendantImage = mKittyImages.get(descendant.getImageId());
                    if (descendantImage != null) placeKittyImage(descendant, descendantImage);
                }
            }
            return;
        }

        if (parentImageId != KittyImage.IMAGE_ID__NONE &&
            (placeCol < 0 || placeCol >= mColumns || placeRow < 0 || placeRow >= mRows)) {
            // The placement is outside of the screen, so there is nothing to display.
            return;
        }

        int[] cursorDelta = mScreen.addTerminalBitmapForKittyImage(storedImage.mFormat, storedImage.mImage,
            storedImage.mPixelWidth, storedImage.mPixelHeight,
            kittyImage.getSourceX(), kittyImage.getSourceY(),
            kittyImage.getSourceWidth(), kittyImage.getSourceHeight(),
            placeCol, placeRow, mCellWidthPixels, mCellHeightPixels,
            kittyImage.getWidthPixels(mCellWidthPixels), kittyImage.getHeightPixels(mCellHeightPixels),
            kittyImage.shouldPreserveAspectRatio(),
            imageId, storedImage.mImageNumber, placementId,
            kittyImage.getZIndex(), (int) kittyImage.getOffsetX(), (int) kittyImage.getOffsetY(),
            parentImageId, parentPlacementId, storedImage);

        // A bitmap always covers at least one column if it was created successfully.
        if (cursorDelta[1] < 1) {
            kittyImage.setStateFailed(KittyImage.ERROR__EBADPNG, "displaying image failed");
            return;
        }

        if (parentImageId != KittyImage.IMAGE_ID__NONE) {
            mKittyRelativePlacements.add(kittyImage);
        }

        if (descendants != null) {
            for (KittyImage descendant : descendants) {
                KittyStoredImage descendantImage = mKittyImages.get(descendant.getImageId());
                if (descendantImage != null) placeKittyImage(descendant, descendantImage);
            }
        }

        // The `C=1` key requires the cursor to be left where it was, which clients that position the
        // cursor themselves before displaying an image rely on. Relative placements never move it.
        if (kittyImage.shouldMoveCursor() && parentImageId == KittyImage.IMAGE_ID__NONE) {
            moveCursorAfterTerminalBitmap(cursorDelta);
        }
    }

    /**
     * Check that the chain of parents of a relative placement is not a cycle and not longer than
     * {@link #KITTY_RELATIVE_PLACEMENT__MAX_DEPTH}, and fail the command with `ECYCLE` or
     * `ETOODEEP` otherwise.
     */
    private boolean checkKittyParentChain(KittyImage kittyImage) {
        long imageId = kittyImage.getImageId();
        long placementId = kittyImage.getPlacementId();
        long parentImageId = kittyImage.getParentImageId();
        long parentPlacementId = kittyImage.getParentPlacementId();
        for (int depth = 1; parentImageId != KittyImage.IMAGE_ID__NONE; depth++) {
            if (parentImageId == imageId && parentPlacementId == placementId) {
                kittyImage.setStateFailed(KittyImage.ERROR__ECYCLE, "relative placement would form a cycle");
                return false;
            }
            if (depth > KITTY_RELATIVE_PLACEMENT__MAX_DEPTH) {
                kittyImage.setStateFailed(KittyImage.ERROR__ETOODEEP, "too many parents of relative placement");
                return false;
            }
            TerminalBitmap parent = mScreen.findKittyPlacement(parentImageId, parentPlacementId);
            if (parent != null) {
                parentImageId = parent.getKittyParentImageId();
                parentPlacementId = parent.getKittyParentPlacementId();
                continue;
            }
            KittyFloatingPlacement floatingParent = findKittyFloatingPlacement(parentImageId, parentPlacementId);
            if (floatingParent == null) break;
            parentImageId = floatingParent.mParentImageId;
            parentPlacementId = floatingParent.mParentPlacementId;
        }
        return true;
    }

    /**
     * Get the commands of the relative placements that descend from the placement
     * {@code (imageId, placementId)} and are still on the screen, parents before their children,
     * and prune the commands whose placement is gone.
     */
    private List<KittyImage> collectKittyRelativeDescendants(long imageId, long placementId) {
        Iterator<KittyImage> it = mKittyRelativePlacements.iterator();
        while (it.hasNext()) {
            KittyImage relative = it.next();
            if (!hasKittyRelativePlacement(relative)) it.remove();
        }

        List<KittyImage> descendants = new ArrayList<>();
        List<long[]> parents = new ArrayList<>();
        parents.add(new long[] {imageId, placementId});
        for (int i = 0; i < parents.size(); i++) {
            long[] parent = parents.get(i);
            for (KittyImage relative : mKittyRelativePlacements) {
                if (relative.getParentImageId() == parent[0] && relative.getParentPlacementId() == parent[1] &&
                    !descendants.contains(relative)) {
                    descendants.add(relative);
                    if (relative.getPlacementId() != KittyImage.PLACEMENT_ID__NONE) {
                        parents.add(new long[] {relative.getImageId(), relative.getPlacementId()});
                    }
                }
            }
            // The floating placements are placed again too, since the parent may no longer be a
            // virtual placement, or be one now.
            Iterator<KittyFloatingPlacement> floatingIt = mKittyFloatingPlacements.values().iterator();
            while (floatingIt.hasNext()) {
                KittyFloatingPlacement floating = floatingIt.next();
                if (floating.mParentImageId == parent[0] && floating.mParentPlacementId == parent[1]) {
                    floatingIt.remove();
                    descendants.add(floating.mCommand);
                    if (floating.mPlacementId != KittyImage.PLACEMENT_ID__NONE) {
                        parents.add(new long[] {floating.mImageId, floating.mPlacementId});
                    }
                }
            }
        }
        mKittyRelativePlacements.removeAll(descendants);
        return descendants;
    }

    /** Whether the relative placement a command created is still on the screen. */
    private boolean hasKittyRelativePlacement(KittyImage relative) {
        TerminalBitmap bitmap = mScreen.findKittyPlacement(relative.getImageId(), relative.getPlacementId());
        return bitmap != null && bitmap.getKittyPlacementId() == relative.getPlacementId() &&
            bitmap.getKittyParentImageId() == relative.getParentImageId() &&
            bitmap.getKittyParentPlacementId() == relative.getParentPlacementId();
    }

    /**
     * Do a kitty graphics `a=f` command to transmit or edit an animation frame.
     *
     * The frame data is drawn at the `x`,`y` pixel position of the frame canvas: a copy of the
     * frame passed with the `c` key, else of the frame `r` that is edited, else a canvas of the
     * `Y` background color (32-bit RGBA, transparent by default). `X=1` replaces the pixels
     * instead of alpha blending them. The `z` key sets the gap of the frame: a new frame gets
     * {@link #ANIMATION_FRAME_GAP__DEFAULT_MS} without it, `0` is ignored and a negative gap
     * makes the frame gapless.
     */
    private void doKittyGraphicsFrame(KittyImage kittyImage) {
        KittyStoredImage storedImage = resolveKittyStoredImage(kittyImage);
        if (storedImage == null) return;

        if (!kittyImage.finishImage()) return;

        Bitmap frameData = decodeKittyBitmap(kittyImage.getFormat(), kittyImage.getDecodedImage(),
            kittyImage.getPixelWidth(), kittyImage.getPixelHeight());
        if (frameData == null) {
            kittyImage.setStateFailed(KittyImage.ERROR__EBADPNG, "invalid frame image data");
            return;
        }

        Bitmap baseBitmap = storedImage.getOrDecodeBaseBitmap();
        if (baseBitmap == null) {
            kittyImage.setStateFailed(KittyImage.ERROR__EBADPNG, "invalid base image data");
            return;
        }

        int targetFrame = kittyImage.getRows(); // r= (1-based; 0 = append new frame)
        int sourceFrame = kittyImage.getColumns(); // c= (1-based; 0 = none)
        int canvasX = kittyImage.getSourceX();
        int canvasY = kittyImage.getSourceY();
        boolean overwrite = kittyImage.getOffsetX() == 1;
        int backgroundColor = rgbaToArgb(kittyImage.getOffsetY());
        boolean hasGap = kittyImage.hasZIndex() && kittyImage.getZIndex() != 0;
        int gapMs = kittyImage.getZIndex();

        synchronized (storedImage) {
            int totalFrames = storedImage.getTotalFrames();
            boolean editFrame = targetFrame >= 1 && targetFrame <= totalFrames;
            if (sourceFrame > totalFrames) {
                kittyImage.setStateFailed(KittyImage.ERROR__ENOENT, "base frame not found");
                return;
            }

            Bitmap canvasBitmap;
            int baseFrame = sourceFrame > 0 ? sourceFrame : (editFrame ? targetFrame : 0);
            if (baseFrame > 0) {
                canvasBitmap = storedImage.getFrameBitmap(baseFrame).copy(Bitmap.Config.ARGB_8888, true);
            } else {
                canvasBitmap = Bitmap.createBitmap(baseBitmap.getWidth(), baseBitmap.getHeight(), Bitmap.Config.ARGB_8888);
                if (backgroundColor != 0) canvasBitmap.eraseColor(backgroundColor);
            }

            Canvas canvas = new Canvas(canvasBitmap);
            Paint paint = new Paint();
            if (overwrite) {
                paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
            }
            canvas.drawBitmap(frameData, canvasX, canvasY, paint);

            if (!editFrame) {
                // A loading animation that waits on its last frame continues with the new one.
                if (storedImage.mAnimState == ANIMATION_STATE__LOADING &&
                    storedImage.mCurrentFrameIndex >= totalFrames - 1) {
                    storedImage.mLastFrameTimeMs = System.currentTimeMillis();
                }
                storedImage.mFrames.add(new KittyAnimationFrame(canvasBitmap,
                    hasGap ? gapMs : ANIMATION_FRAME_GAP__DEFAULT_MS));
            } else {
                if (targetFrame == 1) {
                    storedImage.mDecodedBitmap = canvasBitmap;
                } else {
                    storedImage.mFrames.get(targetFrame - 2).mBitmap = canvasBitmap;
                }
                if (hasGap) storedImage.setFrameGapMs(targetFrame, gapMs);
            }
            storedImage.mFrameVersion++;
            storedImage.mCachedScaledBitmap = null;
        }
    }

    /** Convert a 32-bit RGBA color of the kitty graphics protocol to an Android ARGB color. */
    static int rgbaToArgb(long rgba) {
        int color = (int) rgba;
        return (color >>> 8) | (color << 24);
    }

    /**
     * Do a kitty graphics `a=a` command to control animation playback: `s` stops (`1`), plays in
     * loading mode that waits for more frames on the last one (`2`) or plays (`3`) the animation,
     * `v` sets how often it loops, `c` the current frame, and `r` with `z` the gap of a frame.
     */
    private void doKittyGraphicsAnimate(KittyImage kittyImage) {
        KittyStoredImage storedImage = resolveKittyStoredImage(kittyImage);
        if (storedImage == null) return;

        synchronized (storedImage) {
            int loopCount = kittyImage.getPixelHeight(); // v= (0 = ignored, 1 = infinite, N = N - 1 plays)
            if (loopCount > 0) {
                storedImage.mLoopCount = loopCount;
                storedImage.resetLoops();
            }

            int state = kittyImage.getPixelWidth(); // s=
            if (state == ANIMATION_STATE__STOPPED) {
                storedImage.mAnimState = state;
                // Stopping resets the loop counter.
                storedImage.resetLoops();
            } else if (state == ANIMATION_STATE__LOADING || state == ANIMATION_STATE__RUNNING) {
                if (storedImage.mAnimState == ANIMATION_STATE__STOPPED) {
                    storedImage.mLastFrameTimeMs = System.currentTimeMillis();
                }
                storedImage.mAnimState = state;
            }

            int currentFrame = kittyImage.getColumns(); // c= (1-based)
            if (currentFrame >= 1 && currentFrame <= storedImage.getTotalFrames()) {
                storedImage.mCurrentFrameIndex = currentFrame - 1;
                storedImage.mLastFrameTimeMs = System.currentTimeMillis();
            }

            int targetFrame = kittyImage.getRows(); // r= (1-based)
            if (targetFrame >= 1 && kittyImage.hasZIndex() && kittyImage.getZIndex() != 0) {
                storedImage.setFrameGapMs(targetFrame, kittyImage.getZIndex());
            }
        }
    }

    /**
     * Do a kitty graphics `a=c` command to compose a rectangle of frame `r` onto frame `c`. The
     * rectangle is `w` by `h` pixels (the whole frame by default) at `X`,`Y` in the source frame
     * and at `x`,`y` in the destination frame. `C=1` replaces the pixels instead of alpha blending.
     */
    private void doKittyGraphicsCompose(KittyImage kittyImage) {
        KittyStoredImage storedImage = resolveKittyStoredImage(kittyImage);
        if (storedImage == null) return;

        int srcFrame = kittyImage.getRows(); // r= (1-based)
        int dstFrame = kittyImage.getColumns(); // c= (1-based)
        if (srcFrame < 1 || dstFrame < 1) {
            kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "missing source or destination frame");
            return;
        }

        synchronized (storedImage) {
            Bitmap src = storedImage.getFrameBitmap(srcFrame);
            Bitmap dst = storedImage.getFrameBitmap(dstFrame);
            if (src == null || dst == null) {
                kittyImage.setStateFailed(KittyImage.ERROR__ENOENT, "animation frame not found");
                return;
            }

            int sx = (int) Math.min(kittyImage.getOffsetX(), Integer.MAX_VALUE);
            int sy = (int) Math.min(kittyImage.getOffsetY(), Integer.MAX_VALUE);
            int dx = kittyImage.getSourceX();
            int dy = kittyImage.getSourceY();
            int w = kittyImage.getSourceWidth() > 0 ? kittyImage.getSourceWidth() : src.getWidth();
            int h = kittyImage.getSourceHeight() > 0 ? kittyImage.getSourceHeight() : src.getHeight();
            if ((long) sx + w > src.getWidth() || (long) sy + h > src.getHeight() ||
                (long) dx + w > dst.getWidth() || (long) dy + h > dst.getHeight()) {
                kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "rectangle out of bounds");
                return;
            }
            if (srcFrame == dstFrame && sx < dx + w && dx < sx + w && sy < dy + h && dy < sy + h) {
                kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "source and destination rectangles overlap");
                return;
            }

            // The source is copied first, since it may be the destination bitmap.
            Bitmap part = Bitmap.createBitmap(src, sx, sy, w, h);
            if (!dst.isMutable()) {
                dst = dst.copy(Bitmap.Config.ARGB_8888, true);
                if (dstFrame == 1) storedImage.mDecodedBitmap = dst;
                else storedImage.mFrames.get(dstFrame - 2).mBitmap = dst;
            }

            Paint paint = null;
            if (!kittyImage.shouldMoveCursor()) { // C=1
                paint = new Paint();
                paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
            }
            new Canvas(dst).drawBitmap(part, dx, dy, paint);
            storedImage.mFrameVersion++;
            storedImage.mCachedScaledBitmap = null;
        }
    }

    private KittyStoredImage resolveKittyStoredImage(KittyImage kittyImage) {
        long imageId = kittyImage.getImageId();
        long imageNumber = kittyImage.getImageNumber();
        if (imageId != KittyImage.IMAGE_ID__NONE && imageNumber != KittyImage.IMAGE_NUMBER__NONE) {
            kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "cannot specify both image id and image number");
            return null;
        }
        KittyStoredImage storedImage = null;
        if (imageId != KittyImage.IMAGE_ID__NONE) {
            storedImage = mKittyImages.get(imageId);
        } else if (imageNumber != KittyImage.IMAGE_NUMBER__NONE) {
            // A command that refers to an image by its number acts on the newest image with it.
            long matchedId = findNewestKittyImageIdByNumber(imageNumber);
            if (matchedId != KittyImage.IMAGE_ID__NONE) {
                storedImage = mKittyImages.get(matchedId);
                kittyImage.setImageId(matchedId);
            }
        } else {
            kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "missing image id");
            return null;
        }
        if (storedImage == null) {
            kittyImage.setStateFailed(KittyImage.ERROR__ENOENT, "no image transmitted for image id");
            return null;
        }
        return storedImage;
    }

    /**
     * Do a kitty graphics `a=d` command.
     *
     * The lowercase delete modes only delete placements. The uppercase ones also free the data of
     * the images whose placements they deleted, but only once nothing references an image any more:
     * no placement on either screen or in the scrollback, and no virtual placement. Virtual
     * placements are only deleted by the `i`, `I`, `n`, `N`, `r` and `R` modes.
     */
    private void doKittyGraphicsDelete(KittyImage kittyImage) {
        char deleteMode = kittyImage.getDeleteMode();
        boolean freeData = Character.isUpperCase(deleteMode);
        switch (deleteMode) {
            case KittyImage.DELETE_MODE__NONE: // The `d` key defaults to `d=a`.
            case KittyImage.DELETE_MODE__ALL:
            case KittyImage.DELETE_MODE__ALL_AND_FREE_DATA:
                // `d=a`/`d=A` deletes all placements visible on screen.
                mScreen.deleteAllKittyImagePlacements();
                mKittyFloatingPlacements.clear();
                if (freeData) {
                    freeKittyImagesIfUnreferenced(new ArrayList<>(mKittyImages.keySet()));
                }
                break;
            case KittyImage.DELETE_MODE__ID:
            case KittyImage.DELETE_MODE__ID_AND_FREE_DATA: {
                long imageId = kittyImage.getImageId();
                if (imageId == KittyImage.IMAGE_ID__NONE) {
                    kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "missing image id");
                    return;
                }

                // Deleting an image that does not exist is not an error as per the protocol. Only
                // the placement passed with the `p` key is deleted if it is passed.
                deleteKittyImagePlacementsById(imageId, kittyImage.getPlacementId(), freeData);
                break;
            }
            case KittyImage.DELETE_MODE__IMAGE_NUMBER:
            case KittyImage.DELETE_MODE__IMAGE_NUMBER_AND_FREE_DATA: {
                long imageNumber = kittyImage.getImageNumber();
                if (imageNumber == KittyImage.IMAGE_NUMBER__NONE) {
                    kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "missing image number");
                    return;
                }
                // Only the newest image with the number is deleted, like every other command that
                // refers to an image by its number.
                long imageId = findNewestKittyImageIdByNumber(imageNumber);
                if (imageId != KittyImage.IMAGE_ID__NONE) {
                    kittyImage.setImageId(imageId);
                    deleteKittyImagePlacementsById(imageId, kittyImage.getPlacementId(), freeData);
                } else {
                    // The image data is gone, but placements of it may still be on the screen.
                    mScreen.deleteKittyImagePlacementsByImageNumber(imageNumber, kittyImage.getPlacementId());
                    removeKittyVirtualPlacementsByNumber(imageNumber, kittyImage.getPlacementId());
                    removeKittyFloatingPlacementsByNumber(imageNumber, kittyImage.getPlacementId());
                    pruneOrphanKittyFloatingPlacements();
                }
                break;
            }
            case KittyImage.DELETE_MODE__CURSOR:
            case KittyImage.DELETE_MODE__CURSOR_AND_FREE_DATA: {
                Set<Long> deletedIds = mScreen.deleteKittyImagePlacementsAt(mCursorCol, mCursorRow);
                deletedIds.addAll(deleteKittyFloatingPlacementsAt(mCursorCol, mCursorRow, null));
                if (freeData) freeKittyImagesIfUnreferenced(deletedIds);
                break;
            }
            case KittyImage.DELETE_MODE__CELL:
            case KittyImage.DELETE_MODE__CELL_AND_FREE_DATA:
            case KittyImage.DELETE_MODE__CELL_Z_INDEX:
            case KittyImage.DELETE_MODE__CELL_Z_INDEX_AND_FREE_DATA: {
                int col = kittyImage.hasSourceX() ? (int) Math.min(kittyImage.getRawX(), Integer.MAX_VALUE) - 1 : 0;
                int row = kittyImage.hasSourceY() ? (int) Math.min(kittyImage.getRawY(), Integer.MAX_VALUE) - 1 : 0;
                if (col < 0 || row < 0) {
                    kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "invalid cell coordinates");
                    return;
                }
                boolean withZIndex = Character.toLowerCase(deleteMode) == KittyImage.DELETE_MODE__CELL_Z_INDEX;
                Integer zIndex = withZIndex ? Integer.valueOf(kittyImage.getZIndex()) : null;
                Set<Long> deletedIds = mScreen.deleteKittyImagePlacementsAt(col, row, zIndex);
                deletedIds.addAll(deleteKittyFloatingPlacementsAt(col, row, zIndex));
                if (freeData) freeKittyImagesIfUnreferenced(deletedIds);
                break;
            }
            case KittyImage.DELETE_MODE__COLUMN:
            case KittyImage.DELETE_MODE__COLUMN_AND_FREE_DATA: {
                int col = kittyImage.hasSourceX() ? (int) Math.min(kittyImage.getRawX(), Integer.MAX_VALUE) - 1 : 0;
                if (col < 0) {
                    kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "invalid column coordinate");
                    return;
                }
                Set<Long> deletedIds = mScreen.deleteKittyImagePlacementsAt(col, -1);
                deletedIds.addAll(deleteKittyFloatingPlacementsAt(col, -1, null));
                if (freeData) freeKittyImagesIfUnreferenced(deletedIds);
                break;
            }
            case KittyImage.DELETE_MODE__ROW:
            case KittyImage.DELETE_MODE__ROW_AND_FREE_DATA: {
                int row = kittyImage.hasSourceY() ? (int) Math.min(kittyImage.getRawY(), Integer.MAX_VALUE) - 1 : 0;
                if (row < 0) {
                    kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "invalid row coordinate");
                    return;
                }
                Set<Long> deletedIds = mScreen.deleteKittyImagePlacementsAt(-1, row);
                deletedIds.addAll(deleteKittyFloatingPlacementsAt(-1, row, null));
                if (freeData) freeKittyImagesIfUnreferenced(deletedIds);
                break;
            }
            case KittyImage.DELETE_MODE__RANGE:
            case KittyImage.DELETE_MODE__RANGE_AND_FREE_DATA: {
                if (!kittyImage.hasSourceX() || !kittyImage.hasSourceY()) {
                    kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "missing id range");
                    return;
                }
                long startId = kittyImage.getRawX();
                long endId = kittyImage.getRawY();
                if (startId < 1 || endId < startId) {
                    kittyImage.setStateFailed(KittyImage.ERROR__EINVAL, "invalid id range");
                    return;
                }
                mMainBuffer.deleteKittyImagePlacementsByIdRange(startId, endId);
                mAltBuffer.deleteKittyImagePlacementsByIdRange(startId, endId);
                removeKittyVirtualPlacementsByIdRange(startId, endId);
                Iterator<KittyFloatingPlacement> floatingIt = mKittyFloatingPlacements.values().iterator();
                while (floatingIt.hasNext()) {
                    long id = floatingIt.next().mImageId;
                    if (id >= startId && id <= endId) floatingIt.remove();
                }
                pruneOrphanKittyFloatingPlacements();
                if (freeData) {
                    List<Long> idsInRange = new ArrayList<>();
                    for (Long id : mKittyImages.keySet()) {
                        if (id >= startId && id <= endId) idsInRange.add(id);
                    }
                    freeKittyImagesIfUnreferenced(idsInRange);
                }
                break;
            }
            case KittyImage.DELETE_MODE__Z_INDEX:
            case KittyImage.DELETE_MODE__Z_INDEX_AND_FREE_DATA: {
                Set<Long> deletedIds = mScreen.deleteKittyImagePlacementsByZIndex(kittyImage.getZIndex());
                Iterator<KittyFloatingPlacement> floatingIt = mKittyFloatingPlacements.values().iterator();
                while (floatingIt.hasNext()) {
                    KittyFloatingPlacement placement = floatingIt.next();
                    if (placement.mZIndex == kittyImage.getZIndex()) {
                        deletedIds.add(placement.mImageId);
                        floatingIt.remove();
                    }
                }
                pruneOrphanKittyFloatingPlacements();
                if (freeData) freeKittyImagesIfUnreferenced(deletedIds);
                break;
            }
            case KittyImage.DELETE_MODE__FRAME:
            case KittyImage.DELETE_MODE__FRAME_AND_FREE_DATA:
                doKittyGraphicsDeleteFrame(kittyImage, freeData);
                break;
            default:
                kittyImage.setStateFailed(KittyImage.ERROR__ENOTSUP, "unsupported delete mode");
                break;
        }
    }

    /**
     * Delete the placements of an image, or only the placement {@code placementId}, on both screens
     * and in the scrollback, and its virtual placements, then free its data if {@code freeData} and
     * nothing references it any more.
     */
    private void deleteKittyImagePlacementsById(long imageId, long placementId, boolean freeData) {
        deleteKittyImagePlacementsEverywhere(imageId, placementId);
        removeKittyVirtualPlacementsById(imageId, placementId);
        removeKittyFloatingPlacements(imageId, placementId);
        pruneOrphanKittyFloatingPlacements();
        if (freeData) freeKittyImageIfUnreferenced(imageId);
    }

    /**
     * Do a kitty graphics `a=d,d=f` or `d=F` command: delete the animation frame passed with the
     * `r` key, or the first frame, of the image passed with the `i` or `I` key. The frame after a
     * deleted first frame becomes the first frame. An image with a single frame keeps it, but
     * `d=F` frees its data if nothing references it.
     */
    private void doKittyGraphicsDeleteFrame(KittyImage kittyImage, boolean freeData) {
        KittyStoredImage storedImage = resolveKittyStoredImage(kittyImage);
        if (storedImage == null) return;

        synchronized (storedImage) {
            int totalFrames = storedImage.getTotalFrames();
            if (totalFrames <= 1) {
                if (freeData) freeKittyImageIfUnreferenced(kittyImage.getImageId());
                return;
            }

            int frame = Math.min(Math.max(1, kittyImage.getRows()), totalFrames); // r= (1-based)
            if (frame == 1) {
                KittyAnimationFrame next = storedImage.mFrames.remove(0);
                storedImage.mDecodedBitmap = next.mBitmap;
                storedImage.mBaseFrameGapMs = next.mGapMs;
            } else {
                storedImage.mFrames.remove(frame - 2);
            }

            int removedIndex = frame - 1;
            if (storedImage.mCurrentFrameIndex > removedIndex ||
                storedImage.mCurrentFrameIndex >= storedImage.getTotalFrames()) {
                storedImage.mCurrentFrameIndex = Math.max(0, storedImage.mCurrentFrameIndex - 1);
            }
            storedImage.mFrameVersion++;
            storedImage.mCachedScaledBitmap = null;
        }
    }

    /** Free the data of each of {@code imageIds} that nothing references any more. */
    private void freeKittyImagesIfUnreferenced(Collection<Long> imageIds) {
        for (Long imageId : imageIds) freeKittyImageIfUnreferenced(imageId);
    }

    /**
     * Free the data of an image if no placement on either screen or in the scrollback and no
     * virtual placement references it any more, as the uppercase delete modes require.
     */
    private void freeKittyImageIfUnreferenced(long imageId) {
        if (mMainBuffer.hasAnyKittyPlacementForImage(imageId) ||
            mAltBuffer.hasAnyKittyPlacementForImage(imageId) ||
            hasKittyVirtualPlacement(imageId) || hasKittyFloatingPlacement(imageId)) {
            return;
        }
        removeKittyImage(imageId);
    }

    /** The id of the newest image with the image number {@code imageNumber}, or {@link KittyImage#IMAGE_ID__NONE}. */
    private long findNewestKittyImageIdByNumber(long imageNumber) {
        // The map is in insertion order, so the last match is the newest image.
        long newestId = KittyImage.IMAGE_ID__NONE;
        for (Map.Entry<Long, KittyStoredImage> entry : mKittyImages.entrySet()) {
            if (entry.getValue().mImageNumber == imageNumber) newestId = entry.getKey();
        }
        return newestId;
    }

    private void removeKittyVirtualPlacementsById(long imageId, long placementId) {
        Iterator<Map.Entry<String, KittyVirtualPlacement>> it = mKittyVirtualPlacements.entrySet().iterator();
        while (it.hasNext()) {
            KittyVirtualPlacement vp = it.next().getValue();
            if (vp.mImageId == imageId && (placementId == KittyImage.PLACEMENT_ID__NONE || vp.mPlacementId == placementId)) {
                it.remove();
            }
        }
    }

    private void deleteKittyImagePlacementsEverywhere(long imageId, long placementId) {
        mMainBuffer.deleteKittyImagePlacements(imageId, placementId);
        mAltBuffer.deleteKittyImagePlacements(imageId, placementId);
    }

    private boolean hasKittyVirtualPlacement(long imageId) {
        for (KittyVirtualPlacement placement : mKittyVirtualPlacements.values()) {
            if (placement.mImageId == imageId) return true;
        }
        return false;
    }

    private void removeKittyVirtualPlacementsByNumber(long imageNumber, long placementId) {
        Iterator<Map.Entry<String, KittyVirtualPlacement>> it = mKittyVirtualPlacements.entrySet().iterator();
        while (it.hasNext()) {
            KittyVirtualPlacement vp = it.next().getValue();
            if (vp.mImageNumber == imageNumber && (placementId == KittyImage.PLACEMENT_ID__NONE || vp.mPlacementId == placementId)) {
                it.remove();
            }
        }
    }

    private void removeKittyVirtualPlacementsByIdRange(long startId, long endId) {
        Iterator<Map.Entry<String, KittyVirtualPlacement>> it = mKittyVirtualPlacements.entrySet().iterator();
        while (it.hasNext()) {
            KittyVirtualPlacement vp = it.next().getValue();
            if (vp.mImageId >= startId && vp.mImageId <= endId) {
                it.remove();
            }
        }
    }

    public KittyVirtualPlacement getKittyVirtualPlacement(long imageId, long placementId) {
        KittyVirtualPlacement exact = mKittyVirtualPlacements.get(imageId + ":" + placementId);
        if (exact != null) return exact;
        if (placementId == 0) {
            for (KittyVirtualPlacement vp : mKittyVirtualPlacements.values()) {
                if (vp.mImageId == imageId) return vp;
            }
        }
        return null;
    }

    /** The floating placement {@code (imageId, placementId)}, or any of the image if {@code placementId} is none. */
    private KittyFloatingPlacement findKittyFloatingPlacement(long imageId, long placementId) {
        for (KittyFloatingPlacement placement : mKittyFloatingPlacements.values()) {
            if (placement.mImageId == imageId &&
                (placementId == KittyImage.PLACEMENT_ID__NONE || placement.mPlacementId == placementId)) {
                return placement;
            }
        }
        return null;
    }

    private boolean hasKittyFloatingPlacement(long imageId) {
        return findKittyFloatingPlacement(imageId, KittyImage.PLACEMENT_ID__NONE) != null;
    }

    private void removeKittyFloatingPlacements(long imageId, long placementId) {
        Iterator<KittyFloatingPlacement> it = mKittyFloatingPlacements.values().iterator();
        while (it.hasNext()) {
            KittyFloatingPlacement placement = it.next();
            if (placement.mImageId == imageId &&
                (placementId == KittyImage.PLACEMENT_ID__NONE || placement.mPlacementId == placementId)) {
                it.remove();
            }
        }
    }

    private void removeKittyFloatingPlacementsByNumber(long imageNumber, long placementId) {
        Iterator<KittyFloatingPlacement> it = mKittyFloatingPlacements.values().iterator();
        while (it.hasNext()) {
            KittyFloatingPlacement placement = it.next();
            if (placement.mImageNumber == imageNumber &&
                (placementId == KittyImage.PLACEMENT_ID__NONE || placement.mPlacementId == placementId)) {
                it.remove();
            }
        }
    }

    /**
     * Delete the floating placements whose parent is gone, which could never be positioned again,
     * as kitty deletes the relative placements of a deleted placement.
     */
    private void pruneOrphanKittyFloatingPlacements() {
        boolean removed;
        do {
            removed = false;
            Iterator<KittyFloatingPlacement> it = mKittyFloatingPlacements.values().iterator();
            while (it.hasNext()) {
                KittyFloatingPlacement placement = it.next();
                if (getKittyVirtualPlacement(placement.mParentImageId, placement.mParentPlacementId) == null &&
                    findKittyFloatingPlacement(placement.mParentImageId, placement.mParentPlacementId) == null) {
                    it.remove();
                    removed = true;
                }
            }
        } while (removed);
    }

    /**
     * Delete the floating placements that intersect the cell {@code (col, row)} of the screen, where
     * a negative {@code col} or {@code row} matches every column or row, and only those with the
     * z-index {@code zIndex} if it is not null.
     *
     * @return The ids of the images of the deleted placements.
     */
    private Set<Long> deleteKittyFloatingPlacementsAt(int col, int row, Integer zIndex) {
        Set<Long> deletedIds = new HashSet<>();
        if (mKittyFloatingPlacements.isEmpty()) return deletedIds;
        KittyPlaceholderOrigins origins = mScreen::findKittyPlaceholderOrigin;
        Iterator<KittyFloatingPlacement> it = mKittyFloatingPlacements.values().iterator();
        while (it.hasNext()) {
            KittyFloatingPlacement placement = it.next();
            if (zIndex != null && placement.mZIndex != zIndex) continue;
            int[] origin = resolveKittyFloatingOrigin(placement, origins);
            int[] geometry = getKittyFloatingPlacementGeometry(placement);
            if (origin == null || geometry == null) continue;
            int cols = Math.max(1, (geometry[4] + placement.mOffsetX + mCellWidthPixels - 1) / mCellWidthPixels);
            int rows = Math.max(1, (geometry[5] + placement.mOffsetY + mCellHeightPixels - 1) / mCellHeightPixels);
            boolean inColumn = col < 0 || (col >= origin[1] && col < origin[1] + cols);
            boolean inRow = row < 0 || (row >= origin[0] && row < origin[0] + rows);
            if (inColumn && inRow) {
                deletedIds.add(placement.mImageId);
                it.remove();
            }
        }
        if (!deletedIds.isEmpty()) pruneOrphanKittyFloatingPlacements();
        return deletedIds;
    }

    /** Whether there are any {@link KittyFloatingPlacement}s to draw. */
    public boolean hasKittyFloatingPlacements() {
        return !mKittyFloatingPlacements.isEmpty();
    }

    /** The {@link KittyFloatingPlacement}s, oldest first. */
    public List<KittyFloatingPlacement> getKittyFloatingPlacements() {
        return new ArrayList<>(mKittyFloatingPlacements.values());
    }

    /**
     * The 0-based {@code (row, column)} of the top left cell of a floating placement: its offset
     * from its parent, which is a virtual placement positioned by {@code origins} or another
     * floating placement, or null if its parent is not shown.
     */
    public int[] resolveKittyFloatingOrigin(KittyFloatingPlacement placement, KittyPlaceholderOrigins origins) {
        int row = 0;
        int col = 0;
        for (int depth = 0; depth <= KITTY_RELATIVE_PLACEMENT__MAX_DEPTH; depth++) {
            row += placement.mParentOffsetRows;
            col += placement.mParentOffsetCols;
            if (getKittyVirtualPlacement(placement.mParentImageId, placement.mParentPlacementId) != null) {
                int[] origin = origins.get(placement.mParentImageId, placement.mParentPlacementId);
                return origin == null ? null : new int[] {origin[0] + row, origin[1] + col};
            }
            placement = findKittyFloatingPlacement(placement.mParentImageId, placement.mParentPlacementId);
            if (placement == null) return null;
        }
        return null;
    }

    /**
     * The part of its image a floating placement shows and the size it is drawn at, as
     * {@code {sourceX, sourceY, sourceWidth, sourceHeight, width, height}} in pixels, or null if the
     * image has no data or the part is empty.
     */
    public int[] getKittyFloatingPlacementGeometry(KittyFloatingPlacement placement) {
        Bitmap bitmap = getKittyImageBitmap(placement.mImageId);
        if (bitmap == null) return null;
        int sx = Math.max(0, placement.mSourceX);
        int sy = Math.max(0, placement.mSourceY);
        int sw = placement.mSourceWidth > 0 ? Math.min(placement.mSourceWidth, bitmap.getWidth() - sx) : bitmap.getWidth() - sx;
        int sh = placement.mSourceHeight > 0 ? Math.min(placement.mSourceHeight, bitmap.getHeight() - sy) : bitmap.getHeight() - sy;
        if (sw < 1 || sh < 1) return null;
        int[] size = TerminalBitmap.getScaledImageSize(sw, sh, placement.mWidthPixels, placement.mHeightPixels,
            placement.mPreserveAspectRatio);
        if (size[0] < 1 || size[1] < 1) return null;
        return new int[] {sx, sy, sw, sh, size[0], size[1]};
    }

    public Bitmap getKittyImageBitmap(long imageId) {
        KittyStoredImage stored = mKittyImages.get(imageId);
        if (stored == null) return null;
        return stored.getCurrentBitmap(0, 0, -1, -1, -1, -1, true);
    }

    public int getKittyImageNextFrameDelayMs() {
        int minDelay = -1;
        for (KittyStoredImage img : mKittyImages.values()) {
            int delay = img.getNextFrameDelayMs();
            if (delay > 0 && (minDelay < 0 || delay < minDelay)) {
                minDelay = delay;
            }
        }
        return minDelay;
    }

    /**
     * Send the response for a kitty graphics command as per the quiet level passed with its `q` key.
     *
     * The success response is `ESC _ G i=<id>[,I=<number>] ; OK ST` and the error response is
     * `ESC _ G i=<id>[,I=<number>] ; <error code> : <error message> ST`.
     */
    private void respondToKittyGraphicsCommand(KittyImage kittyImage) {
        // A response cannot be matched with the command that caused it without an image id or number.
        long imageId = kittyImage.getImageId();
        long imageNumber = kittyImage.getImageNumber();
        if (imageId == KittyImage.IMAGE_ID__NONE && imageNumber == KittyImage.IMAGE_NUMBER__NONE) return;

        int quiet = kittyImage.getQuiet();
        String idPart = "i=" + imageId + (imageNumber != KittyImage.IMAGE_NUMBER__NONE ? ",I=" + imageNumber : "") +
            (kittyImage.getPlacementId() != KittyImage.PLACEMENT_ID__NONE ? ",p=" + kittyImage.getPlacementId() : "") +
            (!kittyImage.isFailed() ? kittyImage.getFeatureQueryResponse() : "");

        if (!kittyImage.isFailed()) {
            if (quiet >= KittyImage.QUIET__SUCCESS) return;
            mSession.write("\033_G" + idPart + ";OK\033\\");
        } else {
            if (quiet >= KittyImage.QUIET__ALL) return;
            mSession.write("\033_G" + idPart + ";" + kittyImage.getErrorCode() + ":" + kittyImage.getErrorMessage() + "\033\\");
        }
    }

    private long allocateKittyImageId() {
        while (mKittyImages.containsKey(mNextKittyImageId) || mNextKittyImageId == KittyImage.IMAGE_ID__NONE) {
            mNextKittyImageId++;
            if (mNextKittyImageId > KittyImage.IMAGE_ID__MAX) {
                mNextKittyImageId = 1;
            }
        }
        long id = mNextKittyImageId++;
        if (mNextKittyImageId > KittyImage.IMAGE_ID__MAX) {
            mNextKittyImageId = 1;
        }
        return id;
    }

    /**
     * Store the image transmitted for a kitty graphics image id so that it can be displayed again
     * with an `a=p` command and freed with an `a=d,d=I` command.
     */
    private void storeKittyImage(long imageId, KittyStoredImage storedImage) {
        // Reusing an image id replaces its data and all placements, including references in
        // scrollback, as required by the protocol.
        deleteKittyImagePlacementsEverywhere(imageId, KittyImage.PLACEMENT_ID__NONE);
        removeKittyVirtualPlacementsById(imageId, KittyImage.PLACEMENT_ID__NONE);
        removeKittyImage(imageId);

        if (storedImage.mImage.length > KITTY_IMAGES__MAX_TOTAL_SIZE) {
            Logger.logWarn(mClient, LOG_TAG, "Not storing kitty graphics image " + imageId + " with" +
                " size " + storedImage.mImage.length + " greater than max total size " + KITTY_IMAGES__MAX_TOTAL_SIZE);
            return;
        }

        mKittyImages.put(imageId, storedImage);
        mKittyImagesTotalSize += storedImage.mImage.length;

        // Evict the oldest images if the storage limits are exceeded.
        Iterator<Map.Entry<Long, KittyStoredImage>> iterator = mKittyImages.entrySet().iterator();
        while (iterator.hasNext() &&
            (mKittyImages.size() > KITTY_IMAGES__MAX_COUNT || mKittyImagesTotalSize > KITTY_IMAGES__MAX_TOTAL_SIZE)) {
            Map.Entry<Long, KittyStoredImage> entry = iterator.next();
            if (entry.getKey() == imageId) continue;
            mKittyImagesTotalSize -= entry.getValue().mImage.length;
            iterator.remove();
        }
    }

    /** Remove the image stored for a kitty graphics image id. */
    private void removeKittyImage(long imageId) {
        KittyStoredImage storedImage = mKittyImages.remove(imageId);
        if (storedImage != null) {
            mKittyImagesTotalSize -= storedImage.mImage.length;
        }
    }

    /** Remove the image data stored for all the kitty graphics image ids, and their virtual and relative placements. */
    private void clearKittyImages() {
        mKittyImages.clear();
        mKittyImagesTotalSize = 0;
        mKittyVirtualPlacements.clear();
        mKittyRelativePlacements.clear();
        mKittyFloatingPlacements.clear();
    }

    /**
     * Get the length of the image data stored for a kitty graphics image id, or `-1` if no image
     * data is stored for it.
     */
    public int getKittyImageDataLength(long imageId) {
        KittyStoredImage storedImage = mKittyImages.get(imageId);
        return storedImage != null ? storedImage.mImage.length : -1;
    }

    /**
     * Move the cursor to after a {@link TerminalBitmap} that was added to the screen.
     *
     * If the image fits on the screen, then the cursor is moved to the column after the image on the
     * last row the image covers, otherwise it is wrapped to the first column of the row after the
     * image.
     *
     * **Note that this changes the behaviour of sixel and iTerm images as well.** The condition to
     * check if the image fits was `col < mColumns - 1`, which treated an image that ends exactly at
     * the last column of the screen as if it did not fit, and so consumed one row more than the image
     * covers and left the cursor at the first column of it. An image that ends exactly at the last
     * column does fit, so the condition must be `col < mColumns`. Check the `0003` patch in the pull
     * request for this as a standalone change.
     *
     * @param cursorDelta The cursor delta returned by
     * {@link TerminalBuffer#addTerminalBitmapForImage(byte[], int, int, int, int, int, int, boolean)},
     * where the first value is the number of rows the bitmap covers on the screen and the second
     * value is the number of columns. The array is not modified, since it is the
     * {@link TerminalBitmap#getCursorDelta()} array of the bitmap itself.
     */
    void moveCursorAfterTerminalBitmap(int[] cursorDelta) {
        int rows = cursorDelta[0];
        int col = cursorDelta[1] + mCursorCol;
        if (col < mColumns) {
            rows -= 1;
        } else {
            col = 0;
        }
        for (; rows > 0; rows--) {
            doLinefeed();
        }
        mCursorCol = col;
    }




    /**
     * Receive {@link #ESC_OSC}. Check its docs for more info.
     */
    private void receiveOsc(final int b) {
        switch (b) {
            case 7: // Bell.
                doOsc("\007");
                clearOscTypeVariables();
                break;
            case 27: // Escape.
                continueSequence(ESC_OSC__ESC);
                break;
            default:
                if (!collectTerminalControlArgs(b)) return;
                if (mOscType == -1) {
                    setOscTypeVariables();
                }
                break;
        }
    }

    /**
     * Receive {@link #ESC_OSC__ESC}. Check its docs for more info.
     */
    private void receiveOscEsc(final int b) {
        switch (b) {
            case '\\':
                doOsc("\033\\");
                clearOscTypeVariables();
                break;
            default:
                // The ESC character was not followed by a \, so insert the ESC and
                // the current character in arg buffer.
                if (!collectTerminalControlArgs(27)) return;
                if (!collectTerminalControlArgs(b)) return;
                continueSequence(ESC_OSC);
                break;
        }
    }

    /**
     * Set {@link #ESC_OSC} type variables.
     */
    void setOscTypeVariables() {
        if (mOscType >= 0) return;
        if (mTerminalControlArgs.indexOf(":") < 0) return;

        int value = -1;
        int argsLength = mTerminalControlArgs.length();

        // Extract initial $value from initial "$value;..." string.
        for (int i = 0; i < argsLength; i++) {
            char b = mTerminalControlArgs.charAt(i);
            if (b == ';') {
                mOscType = value;
                break;
            } else if (b >= '0' && b <= '9') {
                value = ((value < 0) ? 0 : value * 10) + (b - '0');
            } else {
                mOscType = -2; // Unknown sequence.
                return;
            }
        }

        if (mOscType >= 0) {
            Integer terminalControlArgsCapacity = null;
            Integer terminalControlArgsMaxLength = null;
            switch (mOscType) {
                case 52:
                    // Android has a `~100KB` limit for sharing/sending `UTF-16` encoded `String`
                    // with binder tranasactions, including clipboard, otherwise can result in a
                    // `TransactionTooLargeException`.
                    // - https://www.reddit.com/r/tasker/comments/prro8t/autoshare_crashed_when_i_pasted_the_file_path/
                    terminalControlArgsMaxLength = (100 * 1024)  +
                        /* `52;Pc;` */ 10;
                    break;
                case 1337: // iTerm image command sends the base64 encoded image, do not run complex logic for each byte.
                    mIsFastPathOsc = true;
                    mIgnoreCrLfForOsc = true;
                    // Expect large amount of data for image bytes.
                    // `imgcat` utility splits image bytes into 200-byte chunks when sending with `FilePart=` commands.
                    // - https://github.com/gnachman/iTerm2-shell-integration/blob/d1d4012068c3c6761d5676c28ed73e0e2df2b715/utilities/imgcat#L89
                    // > Older versions of tmux have a limit of 256 bytes for the entire sequence.
                    // - https://iterm2.com/documentation-images.html
                    terminalControlArgsCapacity = 256;
                    terminalControlArgsMaxLength = TerminalBitmap.MAX_BITMAP_SIZE +
                        /* `1337;File=inline=1;size=209715200;name=xxxxxxxxxxxxxxxxxxxxxxxx;width=8192px;height=8192px;preserveAspectRatio=1:` */ 150;
                    break;
            }

            if (terminalControlArgsCapacity != null) {
                ensureTerminalControlArgsCapacity(terminalControlArgsCapacity);
            }

            if (terminalControlArgsMaxLength != null) {
                setTerminalControlArgsMaxLength(terminalControlArgsMaxLength);
            }
        }
    }

    /**
     * Clear {@link #ESC_OSC} type variables.
     */
    public void clearOscTypeVariables() {
        mOscType = -1;
        mIsFastPathOsc = false;
        mIgnoreCrLfForOsc = false;
    }

    /**
     * Handle the `params;URI` part of an `OSC 8` hyperlink command.
     * <p>
     * The URI is validated by {@link TerminalHyperlink#parse(String, String)}. If it is not acceptable,
     * or the command is malformed, the text that follows is shown without a link, so it never gets
     * the link that was set before. The size of the command is limited by
     * {@link #mTerminalControlArgsMaxLength}.
     */
    private void doOscHyperlink(String paramsAndUri) {
        int separator = paramsAndUri.indexOf(';');
        if (separator < 0) {
            mCurrentHyperlink = null;
            return;
        }
        String params = paramsAndUri.substring(0, separator);
        String uri = paramsAndUri.substring(separator + 1);
        if (ZellijTabBar.isControl(uri)) {
            if (mZellijTabBar == null) mZellijTabBar = new ZellijTabBar(this, mSession);
            mCurrentHyperlink = TerminalHyperlink.zellijControl(uri);
            return;
        }
        // An empty URI ends the link, an unacceptable one results in null as well.
        mCurrentHyperlink = TerminalHyperlink.parse(params, uri);
    }

    /** The `OSC 8` hyperlink that new text gets, or `null`. */
    public TerminalHyperlink getCurrentHyperlink() {
        return mCurrentHyperlink;
    }

    /**
     * Do {@link #ESC_OSC}. Check its docs for more info.
     *
     * This handles Set Text Parameters commands.
     *
     * The `bellOrStringTerminator` defines whether `OSC` command terminated with a `BEL` or `ST`.
     */
    private void doOsc(String bellOrStringTerminator) {
        int value = -1;
        String textParameter = "";
        int argsLength = mTerminalControlArgs.length();

        // Extract initial $value from initial "$value;..." string.
        for (int i = 0; i < argsLength; i++) {
            char b = mTerminalControlArgs.charAt(i);
            if (b == ';') {
                // Do not make a copy of `mTerminalControlArgs` for lengthy commands.
                if (value != 1337) {
                    textParameter = mTerminalControlArgs.substring(i + 1);
                }
                break;
            } else if (b >= '0' && b <= '9') {
                value = ((value < 0) ? 0 : value * 10) + (b - '0');
            } else {
                unknownSequence(b);
                return;
            }
        }

        switch (value) {
            case 0: // Change icon name and window title to T.
            case 1: // Change icon name to T.
            case 2: // Change window title to T.
                setTitle(textParameter);
                break;
            case 4:
                // P s = 4 ; c ; spec → Change Color Number c to the color specified by spec. This can be a name or RGB
                // specification as per XParseColor. Any number of c name pairs may be given. The color numbers correspond
                // to the ANSI colors 0-7, their bright versions 8-15, and if supported, the remainder of the 88-color or
                // 256-color table.
                // If a "?" is given rather than a name or RGB specification, xterm replies with a control sequence of the
                // same form which can be used to set the corresponding color. Because more than one pair of color number
                // and specification can be given in one control sequence, xterm can make more than one reply.
                int colorIndex = -1;
                int parsingPairStart = -1;
                for (int i = 0; ; i++) {
                    boolean endOfInput = i == textParameter.length();
                    char b = endOfInput ? ';' : textParameter.charAt(i);
                    if (b == ';') {
                        if (parsingPairStart < 0) {
                            parsingPairStart = i + 1;
                        } else {
                            if (colorIndex < 0 || colorIndex > 255) {
                                unknownSequence(b);
                                return;
                            } else {
                                mColors.tryParseColor(colorIndex, textParameter.substring(parsingPairStart, i));
                                mSession.onColorsChanged();
                                colorIndex = -1;
                                parsingPairStart = -1;
                            }
                        }
                    } else if (parsingPairStart >= 0) {
                        // We have passed a color index and are now going through color spec.
                    } else if (parsingPairStart < 0 && (b >= '0' && b <= '9')) {
                        colorIndex = ((colorIndex < 0) ? 0 : colorIndex * 10) + (b - '0');
                    } else {
                        unknownSequence(b);
                        return;
                    }
                    if (endOfInput) break;
                }
                break;
            case 10: // Set foreground color.
            case 11: // Set background color.
            case 12: // Set cursor color.
                int specialIndex = TextStyle.COLOR_INDEX_FOREGROUND + (value - 10);
                int lastSemiIndex = 0;
                for (int charIndex = 0; ; charIndex++) {
                    boolean endOfInput = charIndex == textParameter.length();
                    if (endOfInput || textParameter.charAt(charIndex) == ';') {
                        try {
                            String colorSpec = textParameter.substring(lastSemiIndex, charIndex);
                            if ("?".equals(colorSpec)) {
                                // Report current color in the same format xterm and gnome-terminal does.
                                int rgb = mColors.mCurrentColors[specialIndex];
                                int r = (65535 * ((rgb & 0x00FF0000) >> 16)) / 255;
                                int g = (65535 * ((rgb & 0x0000FF00) >> 8)) / 255;
                                int b = (65535 * ((rgb & 0x000000FF))) / 255;
                                mSession.write("\033]" + value + ";rgb:" + String.format(Locale.US, "%04x", r) + "/" + String.format(Locale.US, "%04x", g) + "/"
                                    + String.format(Locale.US, "%04x", b) + bellOrStringTerminator);
                            } else {
                                mColors.tryParseColor(specialIndex, colorSpec);
                                mSession.onColorsChanged();
                            }
                            specialIndex++;
                            if (endOfInput || (specialIndex > TextStyle.COLOR_INDEX_CURSOR) || ++charIndex >= textParameter.length())
                                break;
                            lastSemiIndex = charIndex;
                        } catch (NumberFormatException e) {
                            // Ignore.
                        }
                    }
                }
                break;
            case 8:
                // OSC 8 ; params ; URI ST. Hyperlinks, an empty URI ends the link.
                // https://gist.github.com/egmontkob/eb114294efbcd5adb1944c9f3cb5feda
                doOscHyperlink(textParameter);
                break;
            case 52: // Manipulate Selection Data. Skip the optional first selection parameter(s).
                int startIndex = textParameter.indexOf(";") + 1;
                try {
                    String clipboardData = textParameter.substring(startIndex);
                    // Querying the clipboard is not supported, and decoding "?" would clear it.
                    if (clipboardData.equals("?")) break;
                    String clipboardText = new String(Base64.decode(clipboardData, Base64.DEFAULT), StandardCharsets.UTF_8);
                    mSession.onCopyTextToClipboard(clipboardText);
                } catch (Exception e) {
                    Logger.logError(mClient, LOG_TAG, "OSC Manipulate selection, invalid string '" + textParameter + "'");
                }
                break;
            case OSC_TMUX_WINDOWS:
                // Never drawn: the TermuxPP tmux plugin's report of the windows of the attached session.
                mTmuxWindowsReported = true;
                mSession.onTmuxWindowsReport(textParameter);
                break;
            case 9: // iTerm2 desktop notification; ConEmu's numeric sub-commands (9;4 progress, ...) are not.
            {
                TerminalNotification notification = TerminalNotification.fromOsc9(textParameter);
                if (notification != null) mSession.onDesktopNotification(notification);
                break;
            }
            case 99: // kitty desktop notification, possibly in chunks.
            {
                String[] query = {null};
                TerminalNotification notification = mNotifications.feed(textParameter, query);
                if (query[0] != null) {
                    mSession.write("\033]99;" + TerminalNotification.Assembler.queryResponse(
                        query[0].isEmpty() ? null : query[0]) + "\033\\");
                }
                if (notification != null) mSession.onDesktopNotification(notification);
                break;
            }
            case 777: // rxvt-unicode `notify;TITLE;BODY`, also used by foot, Ghostty and WezTerm.
            {
                TerminalNotification notification = TerminalNotification.fromOsc777(textParameter);
                if (notification != null) mSession.onDesktopNotification(notification);
                break;
            }
            case 104:
                // "104;$c" → Reset Color Number $c. It is reset to the color specified by the corresponding X
                // resource. Any number of c parameters may be given. These parameters correspond to the ANSI colors 0-7,
                // their bright versions 8-15, and if supported, the remainder of the 88-color or 256-color table. If no
                // parameters are given, the entire table will be reset.
                if (textParameter.isEmpty()) {
                    mColors.reset();
                    mSession.onColorsChanged();
                } else {
                    int lastIndex = 0;
                    for (int charIndex = 0; ; charIndex++) {
                        boolean endOfInput = charIndex == textParameter.length();
                        if (endOfInput || textParameter.charAt(charIndex) == ';') {
                            try {
                                int colorToReset = Integer.parseInt(textParameter.substring(lastIndex, charIndex));
                                mColors.reset(colorToReset);
                                mSession.onColorsChanged();
                                if (endOfInput) break;
                                charIndex++;
                                lastIndex = charIndex;
                            } catch (NumberFormatException e) {
                                // Ignore.
                            }
                        }
                    }
                }
                break;
            case 110: // Reset foreground color.
            case 111: // Reset background color.
            case 112: // Reset cursor color.
                mColors.reset(TextStyle.COLOR_INDEX_FOREGROUND + (value - 110));
                mSession.onColorsChanged();
                break;
            case 119: // Reset highlight color.
                break;
            case 1337: // iTerm image
                // - https://iterm2.com/documentation-images.html
                // - https://iterm2.com/documentation-escape-codes.html
                String controlCommandPrefix = mTerminalControlArgs.substring(5, Math.min(19, argsLength));

                if (controlCommandPrefix.startsWith("File=") ||
                    controlCommandPrefix.startsWith("MultipartFile=") ||
                    controlCommandPrefix.startsWith("FilePart=") ||
                    controlCommandPrefix.equals("FileEnd")) {

                    ITermImage iTermImage = null;
                    boolean oscArgsCleared = false;
                    int index;
                    // `File = [optional arguments] : base-64 encoded file contents ^G`
                    if (controlCommandPrefix.startsWith("File=")) {
                        if (mITermImage != null) {
                            Logger.logWarn(mClient, LOG_TAG, "A new iTerm 'File' command received while already processing a 'MultipartFile' command");
                            mITermImage = null; // Unset old image.
                        }

                        iTermImage = new ITermImage(mClient, /* multiPart */ false);
                        if ((index = iTermImage.readArguments(this, mTerminalControlArgs, /* `1337;File=` */ 10)) < 10 ||
                            !iTermImage.readImage(mTerminalControlArgs, index)) {
                            iTermImage = null;
                        } else {
                            // Free image data from memory held in osc command arguments as it is no longer needed.
                            clearTerminalControlArgs();
                            oscArgsCleared = true;
                            if (!iTermImage.decodeImage()) {
                                iTermImage = null;
                            }
                        }
                    }
                    // `MultipartFile = [optional arguments] ^G`
                    else if (controlCommandPrefix.startsWith("MultipartFile=")) {
                        if (mITermImage != null) {
                            Logger.logWarn(mClient, LOG_TAG, "A new iTerm 'MultipartFile' command received while already processing a 'MultipartFile' command");
                            mITermImage = null; // Unset old image.
                        }

                        iTermImage = new ITermImage(mClient, /* multiPart */ true);
                        if (iTermImage.readArguments(this, mTerminalControlArgs, /* `1337;MultipartFile=` */ 19) < 19) {
                            iTermImage = null;
                        } else {
                            mITermImage = iTermImage;
                        }
                    }
                    // `FilePart = base64 encoded file contents ^G`
                    else if (controlCommandPrefix.startsWith("FilePart=")) {
                        if (mITermImage == null) {
                            Logger.logError(mClient, LOG_TAG, "An iTerm 'FilePart' command received without a 'MultipartFile' command preceding it");
                            return;
                        }

                        if (!mITermImage.readImage(mTerminalControlArgs, /* `1337;FilePart=` */ 14)) {
                            mITermImage = null;
                        }
                    }
                    // `FileEnd ^G`
                    else if (controlCommandPrefix.equals("FileEnd")) {
                        if (mITermImage == null) {
                            Logger.logError(mClient, LOG_TAG, "An iTerm 'FileEnd' command received without a 'MultipartFile' command preceding it");
                            return;
                        }

                        iTermImage = mITermImage;
                        mITermImage = null; // Free global reference so that memory is freed at end function.
                        if (
                            !iTermImage.setMultiPartImageRead() ||
                            !iTermImage.decodeImage()) {
                            iTermImage = null;
                        }
                    }

                    // Free image data from memory held in osc command arguments as it is no longer needed.
                    if (!oscArgsCleared)
                        clearTerminalControlArgs();

                    if (iTermImage != null && iTermImage.isImageDecoded()) {
                        // Display image as inline in Terminal.
                        if (iTermImage.isInline()) {
                            int[] cursorDelta = mScreen.addTerminalBitmapForImage(iTermImage.getDecodedImage(),
                                mCursorCol, mCursorRow, mCellWidthPixels, mCellHeightPixels,
                                iTermImage.getWidth(), iTermImage.getHeight(),
                                iTermImage.shouldPreserveAspectRatio());

                            moveCursorAfterTerminalBitmap(cursorDelta);
                        }
                        // Saving files in downloads folder is not supported currently.
                        else {}
                    }
                    break;
                } else if (controlCommandPrefix.startsWith("ReportCellSize")) {
                    mSession.write(String.format(Locale.ENGLISH, "\0331337;ReportCellSize=%d;%d\007", mCellHeightPixels, mCellWidthPixels));
                }

                // Free image from memory for any non `MultipartFile=` related commands.
                mITermImage = null;
            default:
                unknownParameter(value);
                break;
        }

        // Free image from memory if an incomplete `MultipartFile` command was received without a `FileEnd`.
        // The `mITermImage` cannot set to `null` in `clearOscTypeVariables()` as sequential
        // OSC commands will be received for `MultipartFile` commands, and the variable is required
        // to be set until the final `FileEnd` command is received.
        if (mITermImage != null && value != 1337) {
            mITermImage = null;
        }

        finishSequence();
    }

    private void blockClear(int sx, int sy, int w) {
        blockClear(sx, sy, w, 1);
    }

    private void blockClear(int sx, int sy, int w, int h) {
        mScreen.blockSet(sx, sy, w, h, ' ', getStyle());
    }

    private long getStyle() {
        return TextStyle.encode(mForeColor, mBackColor, mEffect);
    }

    /** "CSI P_m h" for set or "CSI P_m l" for reset ANSI mode. */
    private void doSetMode(boolean newValue) {
        int modeBit = getArg0(0);
        switch (modeBit) {
            case 4: // Set="Insert Mode". Reset="Replace Mode". (IRM).
                mInsertMode = newValue;
                break;
            case 20: // Normal Linefeed (LNM).
                unknownParameter(modeBit);
                // http://www.vt100.net/docs/vt510-rm/LNM
                break;
            case 34:
                // Normal cursor visibility - when using TERM=screen, see
                // http://www.gnu.org/software/screen/manual/html_node/Control-Sequences.html
                break;
            default:
                unknownParameter(modeBit);
                break;
        }
    }

    /**
     * NOTE: The parameters of this function respect the {@link #DECSET_BIT_ORIGIN_MODE}. Use
     * {@link #setCursorRowCol(int, int)} for absolute pos.
     */
    private void setCursorPosition(int x, int y) {
        boolean originMode = isDecsetInternalBitSet(DECSET_BIT_ORIGIN_MODE);
        int effectiveTopMargin = originMode ? mTopMargin : 0;
        int effectiveBottomMargin = originMode ? mBottomMargin : mRows;
        int effectiveLeftMargin = originMode ? mLeftMargin : 0;
        int effectiveRightMargin = originMode ? mRightMargin : mColumns;
        int newRow = Math.max(effectiveTopMargin, Math.min(effectiveTopMargin + y, effectiveBottomMargin - 1));
        int newCol = Math.max(effectiveLeftMargin, Math.min(effectiveLeftMargin + x, effectiveRightMargin - 1));
        setCursorRowCol(newRow, newCol);
    }

    private void scrollDownOneLine() {
        mScrollCounter++;
        long currentStyle = getStyle();
        if (mLeftMargin != 0 || mRightMargin != mColumns) {
            // Horizontal margin: Do not put anything into scroll history, just non-margin part of screen up.
            mScreen.blockCopy(mLeftMargin, mTopMargin + 1, mRightMargin - mLeftMargin, mBottomMargin - mTopMargin - 1, mLeftMargin, mTopMargin);
            // .. and blank bottom row between margins:
            mScreen.blockSet(mLeftMargin, mBottomMargin - 1, mRightMargin - mLeftMargin, 1, ' ', currentStyle);
        } else {
            mScreen.scrollDownOneLine(mTopMargin, mBottomMargin, currentStyle);
        }
    }

    /**
     * Process the next ASCII character of a parameter.
     *
     * <p>You must use the ; character to separate parameters and : to separate sub-parameters.
     *
     * <p>Parameter characters modify the action or interpretation of the sequence. Originally
     * you can use up to 16 parameters per sequence, but following at least xterm and alacritty
     * we use a common space for parameters and sub-parameters, allowing 32 in total.
     *
     * <p>All parameters are unsigned, positive decimal integers, with the most significant
     * digit sent first. Any parameter greater than 9999 (decimal) is set to 9999
     * (decimal). If you do not specify a value, a 0 value is assumed. A 0 value
     * or omitted parameter indicates a default value for the sequence. For most
     * sequences, the default value is 1.
     *
     * <p>References:
     * <a href="https://vt100.net/docs/vt510-rm/chapter4.html#S4.3.3">VT510 Video Terminal Programmer Information: Control Sequences</a>
     * <a href="https://github.com/alacritty/vte/issues/22">alacritty/vte: Implement colon separated CSI parameters</a>
     * */
    private void parseArg(int b) {
        if (b >= '0' && b <= '9') {
            if (mArgIndex < mArgs.length) {
                int oldValue = mArgs[mArgIndex];
                int thisDigit = b - '0';
                int value;
                if (oldValue >= 0) {
                    value = oldValue * 10 + thisDigit;
                } else {
                    value = thisDigit;
                }
                if (value > 9999)
                    value = 9999;
                mArgs[mArgIndex] = value;
            }
            continueSequence(mEscapeState);
        } else if (b == ';' || b == ':') {
            if (mArgIndex + 1 < mArgs.length) {
                mArgIndex++;
                if (b == ':') {
                    mArgsSubParamsBitSet |= 1 << mArgIndex;
                }
            } else {
                logError("Too many parameters when in state: " + mEscapeState);
            }
            continueSequence(mEscapeState);
        } else {
            unknownSequence(b);
        }
    }

    private int getArg0(int defaultValue) {
        return getArg(0, defaultValue, true);
    }

    private int getArg1(int defaultValue) {
        return getArg(1, defaultValue, true);
    }

    private int getArg(int index, int defaultValue, boolean treatZeroAsDefault) {
        int result = mArgs[index];
        if (result < 0 || (result == 0 && treatZeroAsDefault)) {
            result = defaultValue;
        }
        return result;
    }



    /** Collect code point in {@link #mTerminalControlArgs}. */
    private boolean collectTerminalControlArgs(int b) {
        // FIXME: Use `Logger.logErrorDebug()` and elsewhere in terminal code when support is added
        //  to prevent logging potentially private data to logcat unless user has increased log level.
        if (mTerminalControlArgs.length() < mTerminalControlArgsMaxLength) {
            try {
                // Appending can cause an increase in capacity and cause an OOM.
                mTerminalControlArgs.appendCodePoint(b);
                continueSequence(mEscapeState);
                return true;
            } catch (Throwable t) {
                if (t instanceof OutOfMemoryError) System.gc();
                Logger.logError(mClient, LOG_TAG, "Terminal control args collect failed for" +
                " char '" + (char) b + "' (numeric value=" + b + ") and" +
                " args string '" + mTerminalControlArgs.substring(0, Math.min(100, mTerminalControlArgs.length())) + "...' with length " + mTerminalControlArgs.length() +
                ": " + t.getMessage());
            }
        } else {
            Logger.logError(mClient, LOG_TAG, "Terminal control args input will" +
                " overflow max args length " + mTerminalControlArgsMaxLength + " for" +
                " char '" + (char) b + "' (numeric value=" + b + ") and" +
                " args string '" + mTerminalControlArgs.substring(0, Math.min(100, mTerminalControlArgs.length())) + "...' with length " + mTerminalControlArgs.length());
        }

        clearTerminalControlArgs();
        finishSequence();
        return false;
    }

    /** Clear {@link #mTerminalControlArgs}. */
    private void clearTerminalControlArgs() {
        mTerminalControlArgsMaxLength = TERMINAL_CONTROL_ARGS__DEFAULT_MAX_LENGTH;

        if (mTerminalControlArgs.capacity() <= TERMINAL_CONTROL_ARGS__INITIAL_CAPACITY) {
            // Mark existing buffer as empty and reuse old array already allocated in
            // `StringBuffer` for future commands if required.
            mTerminalControlArgs.setLength(0);
        } else {
            // `setLength()` will only update internal length marker and not reduce internal array
            // capacity, and to deallocate extra memory `trimToSize()` needs to be called, which
            // creates another smaller array.
            // So just allocate a new object with an array with required initial capacity directly
            // instead of setting length to 0, then trimming to create a smaller array, then
            // increasing capacity again by creating a new array with required initial capacity by
            // calling `ensureCapacity()`.
            mTerminalControlArgs = new StringBuilder(TERMINAL_CONTROL_ARGS__INITIAL_CAPACITY);
        }
    }

    /**
     * Ensure enough capacity for {@link #mTerminalControlArgs} to prevent repeated reallocation of
     * memory and copying as more data is received and appended, like with `append(char)`.
     *
     * The default capacity for {@link #mTerminalControlArgs} is defined by
     * {@link #TERMINAL_CONTROL_ARGS__INITIAL_CAPACITY}.
     *
     * By default, if `StringBuilder` reaches capacity, it sets new capacity to `(oldCapacity * 2) + 2`.
     * So if initial capacity is `16`, and data to be received is 1024 bytes, then 6 reallocations
     * will be done, so command processors should
     * - https://cs.android.com/android/platform/superproject/+/android-16.0.0_r1:libcore/ojluni/src/main/java/java/lang/AbstractStringBuilder.java;l=758
     * - https://cs.android.com/android/platform/superproject/+/android-16.0.0_r1:libcore/ojluni/src/main/java/java/lang/AbstractStringBuilder.java;l=183
     * - https://cs.android.com/android/platform/superproject/+/android-16.0.0_r1:libcore/ojluni/src/main/java/java/lang/AbstractStringBuilder.java;l=210
     *
     * See also {@link StringBuilder#ensureCapacity(int)}.
     *
     * @param capacity The new capacity.
     */
    private void ensureTerminalControlArgsCapacity(int capacity) {
        mTerminalControlArgs.ensureCapacity(capacity);
    }

    /**
     * Set {@link #mTerminalControlArgsMaxLength} in case a command expects a larger input.
     *
     * @param length The new max length.
     */
    private void setTerminalControlArgsMaxLength(int length) {
        if (length > 0) {
            mTerminalControlArgsMaxLength = length;
        }
    }





    private void unimplementedSequence(int b) {
        logError("Unimplemented sequence char '" + (char) b + "' (U+" + String.format("%04x", b) + ")");
        finishSequence();
    }

    private void unknownSequence(int b) {
        logError("Unknown sequence char '" + (char) b + "' (numeric value=" + b + ")");
        finishSequence();
    }

    private void unknownParameter(int parameter) {
        logError("Unknown parameter: " + parameter);
        finishSequence();
    }

    private void logError(String errorType) {
        if (LOG_ESCAPE_SEQUENCES) {
            StringBuilder buf = new StringBuilder();
            buf.append(errorType);
            buf.append(", escapeState=");
            buf.append(mEscapeState);
            boolean firstArg = true;
            if (mArgIndex >= mArgs.length) mArgIndex = mArgs.length - 1;
            for (int i = 0; i <= mArgIndex; i++) {
                int value = mArgs[i];
                if (value >= 0) {
                    if (firstArg) {
                        firstArg = false;
                        buf.append(", args={");
                    } else {
                        buf.append(',');
                    }
                    buf.append(value);
                }
            }
            if (!firstArg) buf.append('}');
            finishSequenceAndLogError(buf.toString());
        }
    }

    private void finishSequenceAndLogError(String error) {
        if (LOG_ESCAPE_SEQUENCES) Logger.logWarn(mClient, LOG_TAG, error);
        finishSequence();
    }

    private void finishSequence() {
        mEscapeState = ESC_NONE;
    }

    /**
     * Send a Unicode code point to the screen.
     *
     * @param codePoint The code point of the character to display
     */
    private void emitCodePoint(int codePoint) {
        mLastEmittedCodePoint = codePoint;
        if (mUseLineDrawingUsesG0 ? mUseLineDrawingG0 : mUseLineDrawingG1) {
            // http://www.vt100.net/docs/vt102-ug/table5-15.html.
            switch (codePoint) {
                case '_':
                    codePoint = ' '; // Blank.
                    break;
                case '`':
                    codePoint = '◆'; // Diamond.
                    break;
                case '0':
                    codePoint = '█'; // Solid block;
                    break;
                case 'a':
                    codePoint = '▒'; // Checker board.
                    break;
                case 'b':
                    codePoint = '␉'; // Horizontal tab.
                    break;
                case 'c':
                    codePoint = '␌'; // Form feed.
                    break;
                case 'd':
                    codePoint = '\r'; // Carriage return.
                    break;
                case 'e':
                    codePoint = '␊'; // Linefeed.
                    break;
                case 'f':
                    codePoint = '°'; // Degree.
                    break;
                case 'g':
                    codePoint = '±'; // Plus-minus.
                    break;
                case 'h':
                    codePoint = '\n'; // Newline.
                    break;
                case 'i':
                    codePoint = '␋'; // Vertical tab.
                    break;
                case 'j':
                    codePoint = '┘'; // Lower right corner.
                    break;
                case 'k':
                    codePoint = '┐'; // Upper right corner.
                    break;
                case 'l':
                    codePoint = '┌'; // Upper left corner.
                    break;
                case 'm':
                    codePoint = '└'; // Left left corner.
                    break;
                case 'n':
                    codePoint = '┼'; // Crossing lines.
                    break;
                case 'o':
                    codePoint = '⎺'; // Horizontal line - scan 1.
                    break;
                case 'p':
                    codePoint = '⎻'; // Horizontal line - scan 3.
                    break;
                case 'q':
                    codePoint = '─'; // Horizontal line - scan 5.
                    break;
                case 'r':
                    codePoint = '⎼'; // Horizontal line - scan 7.
                    break;
                case 's':
                    codePoint = '⎽'; // Horizontal line - scan 9.
                    break;
                case 't':
                    codePoint = '├'; // T facing rightwards.
                    break;
                case 'u':
                    codePoint = '┤'; // T facing leftwards.
                    break;
                case 'v':
                    codePoint = '┴'; // T facing upwards.
                    break;
                case 'w':
                    codePoint = '┬'; // T facing downwards.
                    break;
                case 'x':
                    codePoint = '│'; // Vertical line.
                    break;
                case 'y':
                    codePoint = '≤'; // Less than or equal to.
                    break;
                case 'z':
                    codePoint = '≥'; // Greater than or equal to.
                    break;
                case '{':
                    codePoint = 'π'; // Pi.
                    break;
                case '|':
                    codePoint = '≠'; // Not equal to.
                    break;
                case '}':
                    codePoint = '£'; // UK pound.
                    break;
                case '~':
                    codePoint = '·'; // Centered dot.
                    break;
            }
        }

        final boolean autoWrap = isDecsetInternalBitSet(DECSET_BIT_AUTOWRAP);
        final int displayWidth = WcWidth.width(codePoint);
        final boolean cursorInLastColumn = mCursorCol == mRightMargin - 1;

        if (autoWrap) {
            if (cursorInLastColumn && ((mAboutToAutoWrap && displayWidth == 1) || displayWidth == 2)) {
                mScreen.setLineWrap(mCursorRow);
                mCursorCol = mLeftMargin;
                if (mCursorRow + 1 < mBottomMargin) {
                    mCursorRow++;
                } else {
                    scrollDownOneLine();
                }
            }
        } else if (cursorInLastColumn && displayWidth == 2) {
            // The behaviour when a wide character is output with cursor in the last column when
            // autowrap is disabled is not obvious - it's ignored here.
            return;
        }

        if (mInsertMode && displayWidth > 0) {
            // Move character to right one space.
            int destCol = mCursorCol + displayWidth;
            if (destCol < mRightMargin)
                mScreen.blockCopy(mCursorCol, mCursorRow, mRightMargin - destCol, 1, destCol, mCursorRow);
        }

        int offsetDueToCombiningChar = ((displayWidth <= 0 && mCursorCol > 0 && !mAboutToAutoWrap) ? 1 : 0);
        int column = mCursorCol - offsetDueToCombiningChar;

        // Fix TerminalRow.setChar() ArrayIndexOutOfBoundsException index=-1 exception reported
        // The offsetDueToCombiningChar would never be 1 if mCursorCol was 0 to get column/index=-1,
        // so was mCursorCol changed after the offsetDueToCombiningChar conditional by another thread?
        // TODO: Check if there are thread synchronization issues with mCursorCol and mCursorRow, possibly causing others bugs too.
        if (column < 0) column = 0;
        mScreen.setChar(column, mCursorRow, codePoint, getStyle());
        if (codePoint == 0x10EEEE) {
            mScreen.setUnderlineColorAt(column, mCursorRow, mUnderlineColor);
        }
        if (mCurrentHyperlink != null && displayWidth > 0)
            mScreen.setHyperlink(column, mCursorRow, displayWidth, mCurrentHyperlink);

        if (autoWrap && displayWidth > 0)
            mAboutToAutoWrap = (mCursorCol == mRightMargin - displayWidth);

        mCursorCol = Math.min(mCursorCol + displayWidth, mRightMargin - 1);
    }

    private void setCursorRow(int row) {
        mCursorRow = row;
        mAboutToAutoWrap = false;
    }

    private void setCursorCol(int col) {
        mCursorCol = col;
        mAboutToAutoWrap = false;
    }

    /** Set the cursor mode, but limit it to margins if {@link #DECSET_BIT_ORIGIN_MODE} is enabled. */
    private void setCursorColRespectingOriginMode(int col) {
        setCursorPosition(col, mCursorRow);
    }

    /** TODO: Better name, distinguished from {@link #setCursorPosition(int, int)} by not regarding origin mode. */
    private void setCursorRowCol(int row, int col) {
        mCursorRow = Math.max(0, Math.min(row, mRows - 1));
        mCursorCol = Math.max(0, Math.min(col, mColumns - 1));
        mAboutToAutoWrap = false;
    }

    public int getScrollCounter() {
        return mScrollCounter;
    }

    public void clearScrollCounter() {
        mScrollCounter = 0;
    }

    public boolean isAutoScrollDisabled() {
        return mAutoScrollDisabled;
    }

    public void toggleAutoScrollDisabled() {
        mAutoScrollDisabled = !mAutoScrollDisabled;
    }



    public int getTopRow() {
        return mTopRow;
    }

    public void setTopRow(int topRow) {
        if (ghostty != null) updateGhosttyScreen(topRow);
        mTopRow = topRow;
    }


    /** Reset terminal state so user can interact with it regardless of present state. */
    public void reset() {
        if (mZellijTabBar != null) mZellijTabBar.update(null);
        mNotifications.reset();
        if (ghostty != null) {
            ghostty.reset();
            ghosttyViewport = Integer.MAX_VALUE;
            updateGhosttyScreen(0);
            return;
        }
        setCursorStyle();
        mArgIndex = 0;
        mContinueSequence = false;
        mEscapeState = ESC_NONE;
        mSyncOutputStartNs = 0L;
        mInsertMode = false;
        mTopMargin = mLeftMargin = 0;
        mBottomMargin = mRows;
        mRightMargin = mColumns;
        mAboutToAutoWrap = false;
        mForeColor = mSavedStateMain.mSavedForeColor = mSavedStateAlt.mSavedForeColor = TextStyle.COLOR_INDEX_FOREGROUND;
        mBackColor = mSavedStateMain.mSavedBackColor = mSavedStateAlt.mSavedBackColor = TextStyle.COLOR_INDEX_BACKGROUND;
        mUnderlineColor = mSavedStateMain.mSavedUnderlineColor = mSavedStateAlt.mSavedUnderlineColor = TextStyle.COLOR_INDEX_FOREGROUND;
        setDefaultTabStops();

        mUseLineDrawingG0 = mUseLineDrawingG1 = false;
        mUseLineDrawingUsesG0 = true;

        mSavedStateMain.mSavedCursorRow = mSavedStateMain.mSavedCursorCol = mSavedStateMain.mSavedEffect = mSavedStateMain.mSavedDecFlags = 0;
        mSavedStateAlt.mSavedCursorRow = mSavedStateAlt.mSavedCursorCol = mSavedStateAlt.mSavedEffect = mSavedStateAlt.mSavedDecFlags = 0;
        mCurrentDecSetFlags = 0;
        // Initial wrap-around is not accurate but makes terminal more useful, especially on a small screen:
        setDecsetinternalBit(DECSET_BIT_AUTOWRAP, true);
        setDecsetinternalBit(DECSET_BIT_CURSOR_ENABLED, true);
        setDecsetinternalBit(DECSET_BIT_SIXEL_PRIVATE_COLOR_REGISTERS, true);
        TerminalSixel.resetColorMap(mSixelSharedColorMap);
        mSavedDecSetFlags = mSavedStateMain.mSavedDecFlags = mSavedStateAlt.mSavedDecFlags = mCurrentDecSetFlags;

        // XXX: Should we set terminal driver back to IUTF8 with termios?
        mUtf8Index = mUtf8ToFollow = 0;

        mColors.reset();
        mSession.onColorsChanged();

        clearTerminalControlArgs();
        clearOscTypeVariables();
        clearApcTypeVariables();
        mITermImage = null;
        mKittyImage = null;
        clearKittyImages();
        mCurrentHyperlink = null;
    }

    public String getSelectedText(int x1, int y1, int x2, int y2) {
        return mScreen.getSelectedText(x1, y1, x2, y2);
    }

    /** Get the terminal session's title (null if not set). */
    public String getTitle() {
        if (ghostty != null) return ghostty.title;
        return mTitle;
    }

    /** Change the terminal session's title. */
    private void setTitle(String newTitle) {
        String oldTitle = mTitle;
        mTitle = newTitle;
        if (!Objects.equals(oldTitle, newTitle)) {
            mSession.titleChanged(oldTitle, newTitle);
        }
    }

    /** If DECSET 2004 is set, prefix paste with "\033[200~" and suffix with "\033[201~". */
    public void paste(String text) {
        if (ghostty != null) {
            ghostty.paste(text);
            return;
        }
        // First: Always remove escape key and C1 control characters [0x80,0x9F]:
        text = text.replaceAll("(\u001B|[\u0080-\u009F])", "");
        // Second: Replace all newlines (\n) or CRLF (\r\n) with carriage returns (\r).
        text = text.replaceAll("\r?\n", "\r");

        // Then: Implement bracketed paste mode if enabled:
        boolean bracketed = isDecsetInternalBitSet(DECSET_BIT_BRACKETED_PASTE_MODE);
        if (bracketed) mSession.write("\033[200~");
        mSession.write(text);
        if (bracketed) mSession.write("\033[201~");
    }

    /** If DECSET 1004 is set, send "\033[I" when focus is gained and "\033[O" when it is lost. */
    public void reportFocusChange(boolean hasFocus) {
        boolean enabled = ghostty != null ? ghostty.reportsFocus() : isDecsetInternalBitSet(DECSET_BIT_SEND_FOCUS_EVENTS);
        if (enabled) mSession.write(hasFocus ? "\033[I" : "\033[O");
    }

    /** http://www.vt100.net/docs/vt510-rm/DECSC */
    static final class SavedScreenState {
        /** Saved state of the cursor position, Used to implement the save/restore cursor position escape sequences. */
        int mSavedCursorRow, mSavedCursorCol;
        int mSavedEffect, mSavedForeColor, mSavedBackColor, mSavedUnderlineColor;
        int mSavedDecFlags;
        boolean mUseLineDrawingG0, mUseLineDrawingG1, mUseLineDrawingUsesG0 = true;
    }

    @Override
    public String toString() {
        return "TerminalEmulator[size=" + mScreen.mColumns + "x" + mScreen.mScreenRows + ", margins={" + mTopMargin + "," + mRightMargin + "," + mBottomMargin
            + "," + mLeftMargin + "}]";
    }

}
