package com.termux.terminal;

/** Questions about the terminal in output that was held back stay without an answer. */
public class LateAnswersTest extends TerminalTestCase {

    private static final String QUESTIONS = "\033[c\033[>c\033[>q\033[?2026$p\033[18t\033[14t\033[16t\033[19t";

    public void testQuestionsAreAnswered() {
        withTerminalSized(10, 5);
        enterString(QUESTIONS);
        String answers = mOutput.getOutputAndClear();
        assertTrue(answers, answers.contains("\033[?64;1;2;4;6;9;15;18;21;22c\033[>41;320;0c\033P>|"));
        assertTrue(answers, answers.contains("\033[8;5;10t"));
    }

    public void testStaleQuestionsAreNot() {
        withTerminalSized(10, 5);
        mTerminal.ignoreQuestionsFor(60_000);
        enterString(QUESTIONS);
        assertEquals("", mOutput.getOutputAndClear());
        // The rest of the output is drawn, and what is not about the terminal is answered
        enterString("ab\033[6n");
        assertEquals("\033[1;3R", mOutput.getOutputAndClear());
    }

    public void testLaterOnesAreAgain() {
        withTerminalSized(10, 5);
        mTerminal.ignoreQuestionsFor(0);
        enterString("\033[>c");
        assertEquals("\033[>41;320;0c", mOutput.getOutputAndClear());
    }
}
