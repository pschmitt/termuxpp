package com.termux.terminal;

/**
 * The sixel controls of the emulator. The images themselves cannot be checked in unit tests since
 * the android `Bitmap` class is not available, only how the sequences are parsed and answered.
 */
public class SixelTest extends TerminalTestCase {

    public void testSixelModesAreReportedByDecrqm() {
        withTerminalSized(10, 3);
        // Private color registers are on by default, as in xterm.
        assertEnteringStringGivesResponse("\033[?1070$p", "\033[?1070;1$y");
        assertEnteringStringGivesResponse("\033[?80$p", "\033[?80;2$y");
        assertEnteringStringGivesResponse("\033[?8452$p", "\033[?8452;2$y");

        enterString("\033[?80h\033[?8452h\033[?1070l");
        assertEnteringStringGivesResponse("\033[?1070$p", "\033[?1070;2$y");
        assertEnteringStringGivesResponse("\033[?80$p", "\033[?80;1$y");
        assertEnteringStringGivesResponse("\033[?8452$p", "\033[?8452;1$y");

        // A reset restores the defaults.
        enterString("\033c");
        assertEnteringStringGivesResponse("\033[?1070$p", "\033[?1070;1$y");
        assertEnteringStringGivesResponse("\033[?80$p", "\033[?80;2$y");
    }

    public void testXtsmgraphicsResetsColorRegisters() {
        withTerminalSized(10, 3);
        assertEnteringStringGivesResponse("\033[?1;2;0S", "\033[?1;0;256S");
        // The number of color registers is fixed.
        assertEnteringStringGivesResponse("\033[?1;3;16S", "\033[?1;3;0S");
    }

    public void testHlsColorsAndShortRasterAttributesAreValid() {
        withTerminalSized(10, 3);
        // `"1;1` passes only the pixel aspect ratio, and `#1;1;...` defines an HLS color. Neither may
        // end the sixel sequence, which would print the rest of it as text.
        enterString("\033P0;1;0q\"1;1#1;1;120;50;100#1~~-#2;2;0;100;0!3~\033\\");
        enterString("X");
        assertLinesAre("X         ", "          ", "          ");
    }

    public void testHlsToArgb() {
        // The hue of DEC terminals starts at blue: 0 is blue, 120 red and 240 green.
        assertEquals(0xff0000ff, TerminalSixel.hlsToArgb(0, 50, 100));
        assertEquals(0xffff0000, TerminalSixel.hlsToArgb(120, 50, 100));
        assertEquals(0xff00ff00, TerminalSixel.hlsToArgb(240, 50, 100));
        assertEquals(0xffffffff, TerminalSixel.hlsToArgb(0, 100, 0));
        assertEquals(0xff000000, TerminalSixel.hlsToArgb(300, 0, 100));
        assertEquals(0xff808080, TerminalSixel.hlsToArgb(60, 50, 0));
    }
}
