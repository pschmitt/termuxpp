package com.termux.terminal;

import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Reads a Zellij plugin's tab controls from the live screen, excluding scrollback. */
final class ZellijTabBar {
    static final String PREFIX = "termuxpp://zellij/v1/";

    private final TerminalEmulator terminal;
    private final TerminalOutput output;
    private final Map<String, Cell> cells = new LinkedHashMap<>();
    private String previousReport;

    private static final class Cell {
        final int column, row;
        final String uri, reportLine;

        Cell(int column, int row, String uri, String reportLine) {
            this.column = column;
            this.row = row;
            this.uri = uri;
            this.reportLine = reportLine;
        }
    }

    ZellijTabBar(TerminalEmulator terminal, TerminalOutput output) {
        this.terminal = terminal;
        this.output = output;
    }

    static boolean isControl(String uri) {
        return uri.startsWith(PREFIX) && uri.length() <= TerminalHyperlink.MAX_URI_LENGTH
            && uri.substring(PREFIX.length()).matches("[A-Za-z0-9_-]+");
    }

    void add(String uri, int column, int row) {
        String payload = uri.substring(PREFIX.length());
        if (payload.equals("new")) {
            if (!cells.containsKey("new")) cells.put("new", new Cell(column, row, uri, ""));
            return;
        }

        String line;
        try {
            line = new String(Base64.decode(payload, Base64.URL_SAFE), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return;
        }
        int end = line.indexOf('\t');
        if (end < 0 || !line.substring(0, end).matches("z[0-9]+") || line.indexOf('\n') >= 0) return;
        String id = line.substring(0, end);
        if (!cells.containsKey(id)) cells.put(id, new Cell(column, row, uri, line));
    }

    void update(TerminalBuffer screen) {
        cells.clear();
        if (screen != null) screen.collectZellijControls(this);

        StringBuilder lines = new StringBuilder();
        if (cells.containsKey("new")) {
            for (Cell cell : cells.values()) {
                if (!cell.reportLine.isEmpty()) lines.append(cell.reportLine).append('\n');
            }
        }

        String report = lines.length() == 0 ? null : "zellij-tabs;1;" + Base64.encodeToString(
            lines.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        if (!Objects.equals(report, previousReport)) {
            previousReport = report;
            // Keep clears scoped to this source, since tmux may also have an attachment.
            output.onTmuxWindowsReport(report == null ? "zellij-tabs;1;" : report);
        }
    }

    boolean canClick(String id) {
        Cell cell = cells.get(id);
        return previousReport != null && cell != null
            && terminal.isAlternateBufferActive() && terminal.isMouseTrackingActive()
            && terminal.getScreen().hasZellijControlAt(cell.row, cell.column, cell.uri);
    }

    void click(String id) {
        if (!canClick(id)) return;
        Cell cell = cells.get(id);
        terminal.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, cell.column + 1, cell.row + 1, true);
        terminal.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, cell.column + 1, cell.row + 1, false);
    }
}
