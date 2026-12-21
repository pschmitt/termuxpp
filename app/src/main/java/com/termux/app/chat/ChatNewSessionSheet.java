package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import com.termux.app.terminal.TmuxProgramIcon;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Modern bottom sheet for starting a brand-new coding agent session (Claude, Codex, Agy, OpenCode,
 * or custom configured wrappers like claude-work / claude-auto) with a visual directory card,
 * quick recent-project pills, and an inline interactive folder browser.
 */
final class ChatNewSessionSheet {
    static final class AgentOption {
        @NonNull final String id;
        @NonNull final String label;
        @NonNull final String kind;
        @NonNull final String command;
        @NonNull final String icon;
        @Nullable final Integer color;
        @Nullable final String usageCommand;
        /** The models the host's config offers for this agent; empty when none. */
        @NonNull final List<ChatModels.ModelOption> models;

        AgentOption(@NonNull String id, @NonNull String label, @NonNull String kind,
                    @NonNull String command, @NonNull String icon, @Nullable Integer color,
                    @Nullable String usageCommand) {
            this(id, label, kind, command, icon, color, usageCommand, Collections.emptyList());
        }

        AgentOption(@NonNull String id, @NonNull String label, @NonNull String kind,
                    @NonNull String command, @NonNull String icon, @Nullable Integer color,
                    @Nullable String usageCommand, @NonNull List<ChatModels.ModelOption> models) {
            this.models = models;
            this.id = id;
            this.label = label;
            this.kind = kind;
            this.command = command;
            this.icon = icon;
            this.color = color;
            this.usageCommand = usageCommand;
        }
    }

    static final class HostOption {
        @NonNull final String name;
        @Nullable final String endpointUrl;
        final boolean connected;

        HostOption(@NonNull String name, @Nullable String endpointUrl, boolean connected) {
            this.name = name;
            this.endpointUrl = endpointUrl;
            this.connected = connected;
        }
    }

    interface ClientResolver {
        @Nullable ChatClient resolve(@Nullable String endpointUrl);
    }

    /** Opens a connection to a host that is not connected yet (an ssh session whose forward reaches its daemon). */
    interface HostConnector {
        void connect(@NonNull String host, @NonNull Done done);

        interface Done {
            /** The host's endpoint URL, or {@code null} when it could not be connected. */
            void onResult(@Nullable String endpointUrl);
        }
    }

    interface Listener {
        /** {@code model} is null for the agent's default. */
        void onCreate(@NonNull HostOption host, @NonNull AgentOption agent, @NonNull String cwd,
                      @Nullable String model);
    }

    @NonNull
    static List<HostOption> resolveHosts(@NonNull List<ChatModels.Session> existingSessions,
                                         @Nullable Map<String, String> connectedHosts,
                                         @Nullable String activeHost,
                                         @Nullable String activeEndpoint,
                                         @Nullable String hostsJson) {
        Map<String, HostOption> byLower = new LinkedHashMap<>();
        // 1. Live responsive hosts (including plain SSH hosts with 0 active agents yet)
        if (connectedHosts != null) {
            for (Map.Entry<String, String> entry : connectedHosts.entrySet()) {
                String name = entry.getKey() != null ? entry.getKey().trim() : "";
                String url = entry.getValue();
                if (name.isEmpty() || url == null || url.isEmpty()) continue;
                String key = name.toLowerCase();
                if (!byLower.containsKey(key)) {
                    byLower.put(key, new HostOption(name, url, true));
                }
            }
        }
        for (ChatModels.Session s : existingSessions) {
            if (s.host == null || s.host.trim().isEmpty()) continue;
            String name = s.host.trim();
            String key = name.toLowerCase();
            if (!byLower.containsKey(key)) {
                byLower.put(key, new HostOption(name, s.endpointUrl, true));
            }
        }
        if (activeHost != null && !activeHost.trim().isEmpty()) {
            String name = activeHost.trim();
            String key = name.toLowerCase();
            if (!byLower.containsKey(key)) {
                byLower.put(key, new HostOption(name, activeEndpoint, activeEndpoint != null));
            }
        }
        // 2. Static hosts from sessions.chat.hosts (deduplicated against live hosts)
        if (hostsJson != null && !hostsJson.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(hostsJson);
                for (int i = 0; i < arr.length(); i++) {
                    Object raw = arr.opt(i);
                    String name = null;
                    String url = null;
                    if (raw instanceof String) {
                        name = ((String) raw).trim();
                    } else if (raw instanceof JSONObject) {
                        JSONObject o = (JSONObject) raw;
                        name = o.optString("name", "").trim();
                        if (name.isEmpty()) name = o.optString("host", "").trim();
                        String u = o.optString("url", "").trim();
                        if (!u.isEmpty()) url = u;
                    }
                    if (name == null || name.isEmpty()) continue;
                    String key = name.toLowerCase();
                    if (!byLower.containsKey(key)) {
                        byLower.put(key, new HostOption(name, url, url != null));
                    }
                }
            } catch (Exception ignored) { }
        }
        if (byLower.isEmpty() && activeEndpoint != null) {
            byLower.put("local", new HostOption("local", activeEndpoint, true));
        }
        return new ArrayList<>(byLower.values());
    }

    private static final String USAGE_UNAVAILABLE = "Usage N/A";
    private static final String USAGE_LOADING = "Usage …";
    private static final String USAGE_CONNECTING = "Connecting…";

    private ChatNewSessionSheet() { }

    @NonNull
    static List<AgentOption> resolveAgents(@Nullable String agentsJson) {
        return resolveAgents(agentsJson, null);
    }

    /**
     * The agents to offer: the host daemon's ({@code /v1/agents}, when it sent any) or else the built-in ones,
     * overlaid with the {@code sessions.chat.agents} setting. A configured entry overrides the fields it sets of
     * an entry with the same id (label, command, kind, icon, colour), {@code "enabled": false} removes it, and
     * other ids are added after the host's: the setting is the user's own say on this device, the daemon's list
     * is what the host has installed, and a user who wrote something down means it.
     */
    @NonNull
    static List<AgentOption> resolveAgents(@Nullable String agentsJson,
                                           @Nullable List<ChatClient.HostAgent> hostAgents) {
        Map<String, AgentOption> map = new LinkedHashMap<>();
        if (hostAgents != null && !hostAgents.isEmpty()) {
            for (ChatClient.HostAgent h : hostAgents) {
                // Program icons are drawables by agent kind; the daemon's glyph is for text.
                map.put(h.id, new AgentOption(h.id, h.label, h.kind, h.command, h.kind,
                    h.color != null ? h.color : defaultVariantColor(h.id), null, h.models));
            }
        } else {
            map.put("claude", new AgentOption("claude", "Claude", "claude", "claude", "claude", 0xFFF5A582, null));
            map.put("codex", new AgentOption("codex", "Codex", "codex", "codex", "codex", 0xFF48CDB9, null));
            map.put("agy", new AgentOption("agy", "Agy", "agy", "agy", "agy", 0xFF8BB5FF, null));
            map.put("opencode", new AgentOption("opencode", "OpenCode", "opencode", "opencode", "opencode", null, null));
        }

        if (agentsJson != null && !agentsJson.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(agentsJson);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id", "").trim();
                    if (id.isEmpty()) continue;
                    if (!o.optBoolean("enabled", true)) {
                        map.remove(id);
                        continue;
                    }
                    AgentOption existing = map.get(id);
                    String label = o.optString("label", "").trim();
                    if (label.isEmpty()) label = existing != null ? existing.label : id;
                    String command = o.optString("command", "").trim();
                    if (command.isEmpty()) command = existing != null ? existing.command : id;
                    String kind = o.optString("kind", "").trim().toLowerCase();
                    if (kind.isEmpty()) {
                        kind = existing != null ? existing.kind : inferKind(id, command);
                    }
                    String icon = o.optString("icon", "").trim().toLowerCase();
                    if (icon.isEmpty()) {
                        icon = existing != null ? existing.icon : kind;
                    }
                    Integer color = parseHexColor(o.optString("color", ""));
                    if (color == null) {
                        color = existing != null ? existing.color : defaultVariantColor(id);
                    }
                    String usageCommand = o.optString("usage-command", "").trim();
                    if (usageCommand.isEmpty()) usageCommand = o.optString("usageCommand", "").trim();
                    if (usageCommand.isEmpty()) usageCommand = existing != null ? existing.usageCommand : null;
                    map.put(id, new AgentOption(id, label, kind, command, icon, color, usageCommand,
                        existing != null && existing.kind.equals(kind) ? existing.models : Collections.emptyList()));
                }
            } catch (Exception ignored) { }
        }
        return new ArrayList<>(map.values());
    }

    @Nullable
    private static Integer parseHexColor(@Nullable String hex) {
        if (hex == null) return null;
        String s = hex.trim();
        if (s.isEmpty()) return null;
        if (!s.startsWith("#")) s = "#" + s;
        try {
            return Color.parseColor(s);
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    private static Integer defaultVariantColor(@NonNull String id) {
        String lower = id.toLowerCase();
        if ("claude-work".equals(lower)) return 0xFFAF87FF;
        if ("claude-auto".equals(lower)) return 0xFF005FAF;
        if ("claude".equals(lower)) return 0xFFF5A582;
        if ("codex".equals(lower)) return 0xFF48CDB9;
        if ("agy".equals(lower)) return 0xFF8BB5FF;
        return null;
    }

    @NonNull
    private static String inferKind(@NonNull String id, @NonNull String command) {
        String s = (id + " " + command).toLowerCase();
        if (s.contains("opencode")) return "opencode";
        if (s.contains("codex")) return "codex";
        if (s.contains("agy") || s.contains("antigravity")) return "agy";
        return "claude";
    }

    static void show(@NonNull Context context,
                     @NonNull View themeAnchor,
                     @Nullable ChatClient initialClient,
                     @NonNull ClientResolver clientResolver,
                     @Nullable HostConnector hostConnector,
                     @Nullable String agentsJson,
                     @Nullable String hostsJson,
                     @Nullable Map<String, String> connectedHosts,
                     @Nullable String activeHost,
                     @Nullable String activeEndpoint,
                     @Nullable String defaultAgent,
                     @Nullable String defaultCwd,
                     @NonNull List<ChatModels.Session> existingSessions,
                     @Nullable Integer customAccent,
                     @NonNull Listener listener) {
        List<AgentOption> agents = resolveAgents(agentsJson);
        if (agents.isEmpty()) {
            agents.add(new AgentOption("claude", "Claude", "claude", "claude", "claude", 0xFFF5A582, null));
        }
        List<HostOption> hosts = resolveHosts(existingSessions, connectedHosts, activeHost, activeEndpoint, hostsJson);
        HostOption initialHost = hosts.isEmpty()
            ? new HostOption(activeHost != null && !activeHost.isEmpty() ? activeHost : "local", activeEndpoint, true)
            : hosts.get(0);
        if (activeHost != null && !activeHost.isEmpty()) {
            for (HostOption h : hosts) {
                if (h.name.equalsIgnoreCase(activeHost)) {
                    initialHost = h;
                    break;
                }
            }
        }
        final HostOption[] selectedHost = { initialHost };
        final ChatClient[] activeClient = {
            initialHost.endpointUrl != null ? clientResolver.resolve(initialHost.endpointUrl) : initialClient
        };
        BottomSheetDialog dialog = ChatSheets.create(context);

        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        int accent = customAccent != null
            ? customAccent
            : MaterialColors.getColor(themeAnchor, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);
        int onAccent = ColorUtils.calculateLuminance(accent) < 0.45 ? Color.WHITE : 0xFF141218;

        AgentOption initialAgent = agents.get(0);
        if (defaultAgent != null && !defaultAgent.isEmpty()) {
            for (AgentOption a : agents) {
                if (a.id.equals(defaultAgent) || a.kind.equals(defaultAgent)) {
                    initialAgent = a;
                    break;
                }
            }
        }
        final AgentOption[] selectedAgent = { initialAgent };
        /** The model picked for the selected agent; null is its default (no flag). */
        final String[] selectedModel = { null };
        final Runnable[] refreshModels = new Runnable[1];
        final String[] selectedDir = {
            defaultCwd != null && !defaultCwd.isEmpty() ? defaultCwd : "~"
        };
        final boolean[] browserOpen = {false};
        final String[] browserParent = {null};

        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        float r = dp(context, 22);
        sheetBg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
        sheetBg.setColor(surface);
        sheetBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
        sheet.setBackground(sheetBg);
        sheet.setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 20));

        // Drag handle
        View handle = new View(context);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(context, 2));
        handleBg.setColor(ColorUtils.setAlphaComponent(muted, 95));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(context, 36), dp(context, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(context, 12);
        sheet.addView(handle, handleLp);

        TextView title = new TextView(context);
        title.setText("New conversation");
        title.setTextColor(fg);
        title.setTextSize(16.5f);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.bottomMargin = dp(context, 12);
        sheet.addView(title, titleLp);

        final Runnable[] reloadUsage = new Runnable[1];
        final Runnable[] loadHostAgents = new Runnable[1];
        final Runnable[] loadBrowser = new Runnable[1];
        // Hosts (lower case) whose connection is being opened, and what to do once the selected one is connected.
        final java.util.Set<String> connecting = new java.util.HashSet<>();
        final Runnable[] refreshHosts = new Runnable[1];
        final Runnable[] connectSelected = new Runnable[1];
        final Runnable[] doStart = new Runnable[1];
        final boolean[] startPending = {false};

        // Server / host selector pill row (connected + static hosts, deduplicated)
        if (hosts.size() > 1 || (!hosts.isEmpty() && !hosts.get(0).name.equals("local"))) {
            HorizontalScrollView hostScroll = new HorizontalScrollView(context);
            hostScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout hostRow = new LinearLayout(context);
            hostRow.setOrientation(LinearLayout.HORIZONTAL);
            List<LinearLayout> hostPills = new ArrayList<>();
            List<GradientDrawable> hostDots = new ArrayList<>();
            List<TextView> hostLabels = new ArrayList<>();
            Runnable refreshHostPills = () -> {
                for (int i = 0; i < hostPills.size(); i++) {
                    HostOption h = hosts.get(i);
                    boolean isConnecting = connecting.contains(h.name.toLowerCase());
                    hostDots.get(i).setColor(h.connected ? 0xFFA3BE8C : (isConnecting ? 0xFFEBCB8B : 0xFF6C7086));
                    hostLabels.get(i).setTextColor(h.connected || isConnecting ? fg : muted);
                    boolean active = h.name.equalsIgnoreCase(selectedHost[0].name);
                    GradientDrawable bg = new GradientDrawable();
                    bg.setCornerRadius(dp(context, 14));
                    if (active) {
                        bg.setColor(ColorUtils.setAlphaComponent(accent, 34));
                        bg.setStroke(dp(context, 1), accent);
                    } else {
                        bg.setColor(ColorUtils.setAlphaComponent(shelf, 200));
                        bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
                    }
                    hostPills.get(i).setBackground(bg);
                }
            };
            refreshHosts[0] = refreshHostPills;
            for (int i = 0; i < hosts.size(); i++) {
                final int index = i;
                final HostOption h = hosts.get(i);
                LinearLayout pill = new LinearLayout(context);
                pill.setOrientation(LinearLayout.HORIZONTAL);
                pill.setGravity(Gravity.CENTER_VERTICAL);
                pill.setPadding(dp(context, 10), dp(context, 6), dp(context, 12), dp(context, 6));

                View dot = new View(context);
                GradientDrawable dotBg = new GradientDrawable();
                dotBg.setShape(GradientDrawable.OVAL);
                dotBg.setColor(h.connected ? 0xFFA3BE8C : 0xFF6C7086);
                dot.setBackground(dotBg);
                hostDots.add(dotBg);
                LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(context, 7), dp(context, 7));
                dotLp.setMarginEnd(dp(context, 6));
                pill.addView(dot, dotLp);

                TextView htv = new TextView(context);
                htv.setText(h.name);
                htv.setTextColor(h.connected ? fg : muted);
                htv.setTextSize(12);
                htv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
                htv.setSingleLine(true);
                pill.addView(htv);
                hostLabels.add(htv);

                pill.setOnClickListener(v -> {
                    HostOption current = hosts.get(index);
                    selectedHost[0] = current;
                    activeClient[0] = current.endpointUrl != null ? clientResolver.resolve(current.endpointUrl) : null;
                    startPending[0] = false;
                    if (loadHostAgents[0] != null) loadHostAgents[0].run();
                    refreshHostPills.run();
                    // A host that is not connected yet: open its ssh connection instead of failing later.
                    if (current.endpointUrl == null && connectSelected[0] != null) connectSelected[0].run();
                    if (reloadUsage[0] != null) reloadUsage[0].run();
                    if (browserOpen[0] && loadBrowser[0] != null) loadBrowser[0].run();
                });
                hostPills.add(pill);
                LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i < hosts.size() - 1) pillLp.setMarginEnd(dp(context, 8));
                hostRow.addView(pill, pillLp);
            }
            refreshHostPills.run();
            hostScroll.addView(hostRow);
            LinearLayout.LayoutParams hostScrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hostScrollLp.bottomMargin = dp(context, 12);
            sheet.addView(hostScroll, hostScrollLp);
        }

        // Agent picker row (horizontal scrollable branded tiles so 4, 5, 6+ custom agents never squish)
        HorizontalScrollView agentScroll = new HorizontalScrollView(context);
        agentScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout agentRow = new LinearLayout(context);
        agentRow.setOrientation(LinearLayout.HORIZONTAL);
        agentRow.setBaselineAligned(false);
        List<LinearLayout> tiles = new ArrayList<>();
        Map<String, TextView> usageLabels = new LinkedHashMap<>();
        Map<String, View> usageBars = new LinkedHashMap<>();
        Map<String, FrameLayout> usageTracks = new LinkedHashMap<>();
        Map<String, TextView> paceLabels = new LinkedHashMap<>();
        Runnable refreshTiles = () -> {
            for (int i = 0; i < tiles.size(); i++) {
                boolean active = agents.get(i).id.equals(selectedAgent[0].id);
                GradientDrawable tileBg = new GradientDrawable();
                tileBg.setCornerRadius(dp(context, 14));
                if (active) {
                    tileBg.setColor(ColorUtils.setAlphaComponent(accent, 34));
                    tileBg.setStroke(dp(context, 1), accent);
                } else {
                    tileBg.setColor(ColorUtils.setAlphaComponent(shelf, 200));
                    tileBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
                }
                tiles.get(i).setBackground(tileBg);
            }
            if (refreshModels[0] != null) refreshModels[0].run();
        };

        final Map<String, String> customUsageCmds = new LinkedHashMap<>();
        final boolean[] agentTapped = {false};
        // Builds the tiles of `agents` again: the host's own agents arrive after the sheet is shown.
        final Runnable rebuildTiles = () -> {
            agentRow.removeAllViews();
            tiles.clear();
            usageLabels.clear();
            usageBars.clear();
            usageTracks.clear();
            paceLabels.clear();
            customUsageCmds.clear();
            for (int i = 0; i < agents.size(); i++) {
                final AgentOption opt = agents.get(i);
                LinearLayout tile = new LinearLayout(context);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setGravity(Gravity.CENTER);
                tile.setPadding(dp(context, 10), dp(context, 11), dp(context, 10), dp(context, 10));

                TmuxProgramIcon iconInfo = TmuxProgramIcon.forCommand(opt.icon);
                ImageView iv = new ImageView(context);
                iv.setImageResource(iconInfo.drawable);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                int tint = opt.color != null
                    ? opt.color
                    : (iconInfo.color != TmuxProgramIcon.TEXT_COLOR ? iconInfo.color : fg);
                iv.setImageTintList(ColorStateList.valueOf(tint));
                LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22));
                ivLp.bottomMargin = dp(context, 6);
                tile.addView(iv, ivLp);

                TextView tv = new TextView(context);
                tv.setText(opt.label);
                tv.setTextColor(fg);
                tv.setTextSize(12);
                tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setGravity(Gravity.CENTER);
                tile.addView(tv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                // Compact live usage indicator, always shown so all agent tiles look alike: the usage when the
                // host reports it, otherwise a placeholder.
                TextView usageTv = new TextView(context);
                usageTv.setText(USAGE_UNAVAILABLE);
                usageTv.setTextColor(muted);
                usageTv.setTextSize(10f);
                usageTv.setTypeface(Typeface.MONOSPACE);
                usageTv.setSingleLine(true);
                usageTv.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams uTvLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                uTvLp.topMargin = dp(context, 4);
                tile.addView(usageTv, uTvLp);
                usageLabels.put(opt.id, usageTv);

                FrameLayout track = new FrameLayout(context);
                GradientDrawable trackBg = new GradientDrawable();
                trackBg.setCornerRadius(dp(context, 2));
                trackBg.setColor(ColorUtils.setAlphaComponent(muted, 42));
                track.setBackground(trackBg);
                track.setVisibility(View.INVISIBLE);
                View fill = new View(context);
                track.addView(fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
                LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(dp(context, 56), dp(context, 3));
                trackLp.topMargin = dp(context, 3);
                tile.addView(track, trackLp);
                usageTracks.put(opt.id, track);
                usageBars.put(opt.id, fill);

                // The weekly pace, when the daemon knows it: "+10% pace"
                TextView paceTv = new TextView(context);
                paceTv.setTextSize(9.5f);
                paceTv.setSingleLine(true);
                paceTv.setGravity(Gravity.CENTER);
                paceTv.setVisibility(View.GONE);
                LinearLayout.LayoutParams paceLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                paceLp.topMargin = dp(context, 3);
                tile.addView(paceTv, paceLp);
                paceLabels.put(opt.id, paceTv);

                tile.setOnClickListener(v -> {
                    if (selectedAgent[0] != opt) selectedModel[0] = null;
                    selectedAgent[0] = opt;
                    agentTapped[0] = true;
                    refreshTiles.run();
                });
                tiles.add(tile);

                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    dp(context, 96), ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i < agents.size() - 1) lp.setMarginEnd(dp(context, 8));
                agentRow.addView(tile, lp);
            }
            refreshTiles.run();
            for (AgentOption opt : agents) {
                if (opt.usageCommand != null && !opt.usageCommand.isEmpty()) {
                    customUsageCmds.put(opt.id, opt.usageCommand);
                }
            }
        };
        rebuildTiles.run();
        reloadUsage[0] = () -> {
            ChatClient c = activeClient[0];
            String placeholder = c != null ? USAGE_LOADING
                : (connecting.contains(selectedHost[0].name.toLowerCase()) ? USAGE_CONNECTING : USAGE_UNAVAILABLE);
            for (AgentOption opt : agents) {
                TextView utv = usageLabels.get(opt.id);
                FrameLayout track = usageTracks.get(opt.id);
                if (utv != null) {
                    utv.setText(placeholder);
                    utv.setTextColor(muted);
                }
                if (track != null) track.setVisibility(View.INVISIBLE);
                TextView ptv = paceLabels.get(opt.id);
                if (ptv != null) ptv.setVisibility(View.GONE);
            }
            if (c == null) return;
            HostOption requestedHost = selectedHost[0];
            c.fetchUsage(customUsageCmds, new ChatClient.Callback<Map<String, ChatClient.AgentUsage>>() {
                @Override
                public void onSuccess(Map<String, ChatClient.AgentUsage> usageMap) {
                    if (selectedHost[0] != requestedHost) return;
                    for (AgentOption opt : agents) {
                        ChatClient.AgentUsage u = usageMap.get(opt.id);
                        if (u == null) {
                            TextView utv = usageLabels.get(opt.id);
                            if (utv != null) utv.setText(USAGE_UNAVAILABLE);
                            continue;
                        }
                        TextView utv = usageLabels.get(opt.id);
                        FrameLayout track = usageTracks.get(opt.id);
                        View fill = usageBars.get(opt.id);
                        if (utv == null || track == null || fill == null) continue;
                        int pct = u.primaryPercent != null ? u.primaryPercent
                            : (u.secondaryPercent != null ? u.secondaryPercent : 0);
                        int maxPct = Math.max(
                            u.primaryPercent != null ? u.primaryPercent : 0,
                            u.secondaryPercent != null ? u.secondaryPercent : 0);
                        String text = (u.primaryPercent != null && u.secondaryPercent != null)
                            ? (u.primaryPercent + "% · " + u.secondaryPercent + "%")
                            : (pct + "%");
                        int barColor = maxPct >= 85 ? 0xFFEF5350
                            : (maxPct >= 60 ? 0xFFFFB74D : 0xFFA3BE8C);
                        utv.setText(text);
                        utv.setTextColor(maxPct >= 85 ? 0xFFEF5350 : muted);
                        utv.setVisibility(View.VISIBLE);
                        GradientDrawable fillBg = new GradientDrawable();
                        fillBg.setCornerRadius(dp(context, 2));
                        fillBg.setColor(barColor);
                        fill.setBackground(fillBg);
                        int fillW = Math.max(dp(context, 3), Math.round(dp(context, 56) * (maxPct / 100f)));
                        fill.setLayoutParams(new FrameLayout.LayoutParams(fillW, ViewGroup.LayoutParams.MATCH_PARENT));
                        track.setVisibility(View.VISIBLE);
                        bindPaceLine(paceLabels.get(opt.id), u, context);
                    }
                }

                @Override
                public void onError(@NonNull String message) {
                    if (selectedHost[0] != requestedHost) return;
                    for (TextView utv : usageLabels.values()) utv.setText(USAGE_UNAVAILABLE);
                }
            });
        };
        reloadUsage[0].run();

        // The agents of the selected host's own config (GET /v1/agents) replace the built-in list while that
        // host is connected; the sessions.chat.agents setting still overrides them. Daemons that predate the
        // endpoint answer 404, which leaves the built-in list.
        final HostAgentsMemory hostAgentsByUrl = new HostAgentsMemory();
        final boolean[] showingHostAgents = {false};
        final java.util.function.Consumer<List<ChatClient.HostAgent>> showAgents = hostAgents -> {
            boolean fromHost = hostAgents != null && !hostAgents.isEmpty();
            if (!fromHost && !showingHostAgents[0]) return;
            List<AgentOption> next = resolveAgents(agentsJson, hostAgents);
            if (next.isEmpty()) return;
            // What the user tapped stays; before that the conversation's own agent is preferred.
            String keep = agentTapped[0] || defaultAgent == null || defaultAgent.isEmpty()
                ? selectedAgent[0].id : defaultAgent;
            agents.clear();
            agents.addAll(next);
            AgentOption selected = agents.get(0);
            boolean exact = false;
            for (AgentOption a : agents) {
                if (a.id.equals(keep)) {
                    selected = a;
                    exact = true;
                    break;
                }
            }
            for (AgentOption a : agents) {
                if (exact || agentTapped[0]) break;
                if (a.kind.equals(keep)) {
                    selected = a;
                    break;
                }
            }
            selectedAgent[0] = selected;
            showingHostAgents[0] = fromHost;
            rebuildTiles.run();
            if (reloadUsage[0] != null) reloadUsage[0].run();
        };
        loadHostAgents[0] = () -> {
            HostOption host = selectedHost[0];
            ChatClient c = activeClient[0];
            String url = host.endpointUrl;
            if (c == null || url == null) {
                showAgents.accept(null);
                return;
            }
            List<ChatClient.HostAgent> known = hostAgentsByUrl.get(url);
            showAgents.accept(known);
            if (known != null) return;
            c.listAgents(new ChatClient.Callback<List<ChatClient.HostAgent>>() {
                @Override
                public void onSuccess(List<ChatClient.HostAgent> result) {
                    hostAgentsByUrl.loaded(url, result);
                    if (selectedHost[0] == host && dialog.isShowing()) showAgents.accept(result);
                }

                @Override
                public void onNotFound(@NonNull String body, @NonNull String message) {
                    // An older daemon without the endpoint: remember that, and keep the built-in agents.
                    hostAgentsByUrl.notFound(url);
                }

                @Override
                public void onError(@NonNull String message) {
                    // A timeout or dropped connection says nothing about the agents: remember nothing, and ask
                    // once more shortly while this host is still the selected one.
                    if (!hostAgentsByUrl.failed(url)) return;
                    agentRow.postDelayed(() -> {
                        if (selectedHost[0] == host && dialog.isShowing()) loadHostAgents[0].run();
                    }, 3000);
                }
            });
        };
        loadHostAgents[0].run();
        agentScroll.addView(agentRow);
        LinearLayout.LayoutParams agentRowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        agentRowLp.bottomMargin = dp(context, 14);
        sheet.addView(agentScroll, agentRowLp);

        // Model row: the models of the selected agent's host entry, "Default" (no flag) first. Hidden while the
        // agent offers none.
        HorizontalScrollView modelScroll = new HorizontalScrollView(context);
        modelScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout modelRow = new LinearLayout(context);
        modelRow.setOrientation(LinearLayout.HORIZONTAL);
        modelScroll.addView(modelRow);
        refreshModels[0] = () -> {
            modelRow.removeAllViews();
            List<ChatModels.ModelOption> models = selectedAgent[0].models;
            if (models.isEmpty()) {
                selectedModel[0] = null;
                modelScroll.setVisibility(View.GONE);
                return;
            }
            modelScroll.setVisibility(View.VISIBLE);
            boolean known = false;
            for (ChatModels.ModelOption m : models) known |= m.id.equals(selectedModel[0]);
            if (!known) selectedModel[0] = null;
            addModelChip(context, modelRow, "Default", selectedModel[0] == null, accent, shelf, fg, muted, v -> {
                selectedModel[0] = null;
                refreshModels[0].run();
            });
            for (ChatModels.ModelOption m : models) {
                addModelChip(context, modelRow, m.label, m.id.equals(selectedModel[0]), accent, shelf, fg, muted, v -> {
                    selectedModel[0] = m.id;
                    refreshModels[0].run();
                });
            }
        };
        refreshModels[0].run();
        LinearLayout.LayoutParams modelScrollLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modelScrollLp.bottomMargin = dp(context, 14);
        sheet.addView(modelScroll, modelScrollLp);

        // Selected working directory card (modern tappable surface card)
        TextView dirLabel = new TextView(context);
        dirLabel.setText("Workspace");
        dirLabel.setTextColor(muted);
        dirLabel.setTextSize(11.5f);
        dirLabel.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        LinearLayout.LayoutParams dirLabelLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dirLabelLp.bottomMargin = dp(context, 6);
        sheet.addView(dirLabel, dirLabelLp);

        LinearLayout dirCard = new LinearLayout(context);
        dirCard.setGravity(Gravity.CENTER_VERTICAL);
        dirCard.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(context, 14));
        cardBg.setColor(ColorUtils.setAlphaComponent(shelf, 215));
        cardBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 36));
        dirCard.setBackground(cardBg);

        FrameLayout dirBadge = new FrameLayout(context);
        GradientDrawable dirBadgeBg = new GradientDrawable();
        dirBadgeBg.setShape(GradientDrawable.OVAL);
        dirBadgeBg.setColor(ColorUtils.setAlphaComponent(accent, 34));
        dirBadge.setBackground(dirBadgeBg);
        ImageView dirIcon = new ImageView(context);
        dirIcon.setImageResource(R.drawable.ui_ic_program_files);
        dirIcon.setImageTintList(ColorStateList.valueOf(accent));
        dirIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        dirBadge.addView(dirIcon, new FrameLayout.LayoutParams(dp(context, 17), dp(context, 17), Gravity.CENTER));
        LinearLayout.LayoutParams dirBadgeLp = new LinearLayout.LayoutParams(dp(context, 36), dp(context, 36));
        dirBadgeLp.setMarginEnd(dp(context, 12));
        dirCard.addView(dirBadge, dirBadgeLp);

        LinearLayout dirTextCol = new LinearLayout(context);
        dirTextCol.setOrientation(LinearLayout.VERTICAL);
        TextView dirNameView = new TextView(context);
        dirNameView.setTextColor(fg);
        dirNameView.setTextSize(14);
        dirNameView.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        dirNameView.setSingleLine(true);
        dirNameView.setEllipsize(TextUtils.TruncateAt.END);
        dirTextCol.addView(dirNameView);

        TextView dirPathView = new TextView(context);
        dirPathView.setTextColor(muted);
        dirPathView.setTextSize(11.5f);
        dirPathView.setSingleLine(true);
        dirPathView.setEllipsize(TextUtils.TruncateAt.START);
        dirTextCol.addView(dirPathView);
        dirCard.addView(dirTextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView browsePill = new TextView(context);
        browsePill.setText("Browse");
        browsePill.setTextColor(fg);
        browsePill.setTextSize(11.5f);
        browsePill.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        browsePill.setPadding(dp(context, 10), dp(context, 5), dp(context, 10), dp(context, 5));
        GradientDrawable browseBg = new GradientDrawable();
        browseBg.setCornerRadius(dp(context, 12));
        browseBg.setColor(ColorUtils.setAlphaComponent(muted, 28));
        browsePill.setBackground(browseBg);
        LinearLayout.LayoutParams browseLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        browseLp.setMarginStart(dp(context, 8));
        dirCard.addView(browsePill, browseLp);

        LinearLayout.LayoutParams dirCardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dirCardLp.bottomMargin = dp(context, 10);
        sheet.addView(dirCard, dirCardLp);

        // Quick recent-project pills
        Set<String> quickDirs = new LinkedHashSet<>();
        if (defaultCwd != null && !defaultCwd.isEmpty()) quickDirs.add(defaultCwd);
        for (ChatModels.Session s : existingSessions) {
            if (!s.cwd.isEmpty()) quickDirs.add(s.cwd);
        }
        quickDirs.add("~");
        List<String> quickDirList = new ArrayList<>(quickDirs);
        List<TextView> quickChips = new ArrayList<>();

        Runnable refreshDirCardAndChips = () -> {
            dirNameView.setText(shortDirName(selectedDir[0]));
            dirPathView.setText(shortenHome(selectedDir[0]));
            for (int i = 0; i < quickChips.size(); i++) {
                boolean active = quickDirList.get(i).equals(selectedDir[0]);
                TextView chip = quickChips.get(i);
                GradientDrawable cbg = new GradientDrawable();
                cbg.setCornerRadius(dp(context, 14));
                if (active) {
                    cbg.setColor(ColorUtils.setAlphaComponent(accent, 34));
                    cbg.setStroke(dp(context, 1), accent);
                    chip.setTextColor(fg);
                } else {
                    cbg.setColor(shelf);
                    cbg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 30));
                    chip.setTextColor(muted);
                }
                chip.setBackground(cbg);
            }
        };

        HorizontalScrollView chipScroll = new HorizontalScrollView(context);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(context);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        for (String dir : quickDirList) {
            TextView chip = new TextView(context);
            chip.setText(shortDirName(dir));
            chip.setTextSize(12);
            chip.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            chip.setPadding(dp(context, 11), dp(context, 6), dp(context, 11), dp(context, 6));
            chip.setOnClickListener(v -> {
                selectedDir[0] = dir;
                refreshDirCardAndChips.run();
            });
            quickChips.add(chip);
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chipLp.setMarginEnd(dp(context, 6));
            chipRow.addView(chip, chipLp);
        }
        chipScroll.addView(chipRow);
        LinearLayout.LayoutParams chipScrollLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipScrollLp.bottomMargin = dp(context, 12);
        sheet.addView(chipScroll, chipScrollLp);

        // Expandable inline interactive directory browser
        LinearLayout browserPanel = new LinearLayout(context);
        browserPanel.setOrientation(LinearLayout.VERTICAL);
        browserPanel.setVisibility(View.GONE);
        GradientDrawable browserBg = new GradientDrawable();
        browserBg.setCornerRadius(dp(context, 14));
        browserBg.setColor(ColorUtils.setAlphaComponent(shelf, 185));
        browserBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 30));
        browserPanel.setBackground(browserBg);
        browserPanel.setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 8));

        // Search + Up row inside browser
        LinearLayout browserTop = new LinearLayout(context);
        browserTop.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams browserTopLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        browserTopLp.bottomMargin = dp(context, 8);

        TextView upBtn = new TextView(context);
        upBtn.setText("↑ Up");
        upBtn.setTextColor(fg);
        upBtn.setTextSize(12);
        upBtn.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        upBtn.setPadding(dp(context, 10), dp(context, 7), dp(context, 10), dp(context, 7));
        GradientDrawable upBg = new GradientDrawable();
        upBg.setCornerRadius(dp(context, 10));
        upBg.setColor(ColorUtils.setAlphaComponent(muted, 26));
        upBtn.setBackground(upBg);
        LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        upLp.setMarginEnd(dp(context, 8));
        browserTop.addView(upBtn, upLp);

        EditText filterInput = new EditText(context);
        filterInput.setHint("Filter folders…");
        filterInput.setHintTextColor(muted);
        filterInput.setTextColor(fg);
        filterInput.setTextSize(13);
        filterInput.setSingleLine(true);
        filterInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        filterInput.setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6));
        GradientDrawable filterBg = new GradientDrawable();
        filterBg.setCornerRadius(dp(context, 10));
        filterBg.setColor(surface);
        filterBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 36));
        filterInput.setBackground(filterBg);
        browserTop.addView(filterInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        browserPanel.addView(browserTop, browserTopLp);

        NestedScrollView dirScroll = new NestedScrollView(context);
        LinearLayout dirList = new LinearLayout(context);
        dirList.setOrientation(LinearLayout.VERTICAL);
        dirScroll.addView(dirList, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        browserPanel.addView(dirScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 210)));

        LinearLayout.LayoutParams browserPanelLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        browserPanelLp.bottomMargin = dp(context, 14);
        sheet.addView(browserPanel, browserPanelLp);

        loadBrowser[0] = () -> {
            ChatClient c = activeClient[0];
            if (c == null) {
                dirList.removeAllViews();
                TextView offline = new TextView(context);
                offline.setText((connecting.contains(selectedHost[0].name.toLowerCase())
                    ? "Connecting to " : "Not connected to ") + selectedHost[0].name);
                offline.setTextColor(muted);
                offline.setTextSize(12);
                offline.setPadding(dp(context, 8), dp(context, 12), dp(context, 8), dp(context, 12));
                dirList.addView(offline);
                return;
            }
            dirList.removeAllViews();
            TextView loading = new TextView(context);
            loading.setText("Loading folders…");
            loading.setTextColor(muted);
            loading.setTextSize(12.5f);
            loading.setPadding(dp(context, 8), dp(context, 12), dp(context, 8), dp(context, 12));
            dirList.addView(loading);
            String q = filterInput.getText().toString().trim();
            c.listDirs(selectedDir[0], q.isEmpty() ? null : q, new ChatClient.Callback<ChatClient.DirListing>() {
                @Override
                public void onSuccess(ChatClient.DirListing listing) {
                    selectedDir[0] = listing.current;
                    browserParent[0] = listing.parent;
                    upBtn.setAlpha(listing.parent != null ? 1f : 0.35f);
                    upBtn.setEnabled(listing.parent != null);
                    refreshDirCardAndChips.run();

                    dirList.removeAllViews();
                    if (listing.entries.isEmpty()) {
                        TextView empty = new TextView(context);
                        empty.setText("No subfolders");
                        empty.setTextColor(muted);
                        empty.setTextSize(12.5f);
                        empty.setGravity(Gravity.CENTER);
                        empty.setPadding(dp(context, 8), dp(context, 20), dp(context, 8), dp(context, 20));
                        dirList.addView(empty);
                        return;
                    }
                    for (ChatClient.DirEntry entry : listing.entries) {
                        dirList.addView(buildDirEntryRow(context, entry, fg, muted, surface, accent, v -> {
                            selectedDir[0] = entry.path;
                            filterInput.setText("");
                            refreshDirCardAndChips.run();
                            loadBrowser[0].run();
                        }));
                    }
                }

                @Override
                public void onError(@NonNull String message) {
                    dirList.removeAllViews();
                    TextView err = new TextView(context);
                    err.setText("Could not list folders: " + message);
                    err.setTextColor(muted);
                    err.setTextSize(12);
                    err.setPadding(dp(context, 8), dp(context, 12), dp(context, 8), dp(context, 12));
                    dirList.addView(err);
                }
            });
        };

        upBtn.setOnClickListener(v -> {
            if (browserParent[0] != null) {
                selectedDir[0] = browserParent[0];
                filterInput.setText("");
                refreshDirCardAndChips.run();
                loadBrowser[0].run();
            }
        });

        filterInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (browserOpen[0]) loadBrowser[0].run();
            }
        });

        dirCard.setOnClickListener(v -> {
            browserOpen[0] = !browserOpen[0];
            browserPanel.setVisibility(browserOpen[0] ? View.VISIBLE : View.GONE);
            browsePill.setText(browserOpen[0] ? "Done" : "Browse");
            if (browserOpen[0]) loadBrowser[0].run();
        });

        refreshDirCardAndChips.run();

        // Start button
        TextView startBtn = new TextView(context);
        startBtn.setText("Start conversation");
        startBtn.setTextColor(onAccent);
        startBtn.setTextSize(14.5f);
        startBtn.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        startBtn.setGravity(Gravity.CENTER);
        startBtn.setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12));
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setCornerRadius(dp(context, 14));
        btnBg.setColor(accent);
        startBtn.setBackground(btnBg);
        doStart[0] = () -> {
            HostOption chosenHost = selectedHost[0];
            if (chosenHost.endpointUrl == null) {
                if (hostConnector == null) {
                    android.widget.Toast.makeText(context,
                        "Connect to " + chosenHost.name + " over SSH first",
                        android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                // Start once the connection is up.
                startPending[0] = true;
                startBtn.setText("Connecting to " + chosenHost.name + "…");
                if (connectSelected[0] != null) connectSelected[0].run();
                return;
            }
            String cwd = selectedDir[0].trim();
            dialog.dismiss();
            listener.onCreate(chosenHost, selectedAgent[0], cwd.isEmpty() ? "~" : cwd, selectedModel[0]);
        };
        startBtn.setOnClickListener(v -> doStart[0].run());
        connectSelected[0] = () -> {
            HostOption host = selectedHost[0];
            if (host.endpointUrl != null || hostConnector == null) return;
            String key = host.name.toLowerCase();
            if (!connecting.add(key)) return;
            if (refreshHosts[0] != null) refreshHosts[0].run();
            hostConnector.connect(host.name, url -> {
                connecting.remove(key);
                boolean selected = selectedHost[0].name.equalsIgnoreCase(host.name);
                if (url != null) {
                    HostOption connected = new HostOption(host.name, url, true);
                    for (int i = 0; i < hosts.size(); i++) {
                        if (hosts.get(i).name.equalsIgnoreCase(host.name)) hosts.set(i, connected);
                    }
                    if (selected) {
                        selectedHost[0] = connected;
                        activeClient[0] = clientResolver.resolve(url);
                    }
                } else {
                    android.widget.Toast.makeText(context, "Could not connect to " + host.name
                        + " (see its session)", android.widget.Toast.LENGTH_LONG).show();
                }
                if (refreshHosts[0] != null) refreshHosts[0].run();
                if (!selected) return;
                if (loadHostAgents[0] != null) loadHostAgents[0].run();
                if (reloadUsage[0] != null) reloadUsage[0].run();
                if (browserOpen[0] && loadBrowser[0] != null) loadBrowser[0].run();
                startBtn.setText("Start conversation");
                if (startPending[0]) {
                    startPending[0] = false;
                    if (url != null && dialog.isShowing()) doStart[0].run();
                }
            });
            if (reloadUsage[0] != null) reloadUsage[0].run();
            if (browserOpen[0] && loadBrowser[0] != null) loadBrowser[0].run();
        };
        // The preselected host may not be connected yet either.
        if (selectedHost[0].endpointUrl == null) connectSelected[0].run();
        sheet.addView(startBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ChatSheets.show(dialog, sheet, 0.55f, ViewGroup.LayoutParams.WRAP_CONTENT, true);
    }

    private static View buildDirEntryRow(@NonNull Context context,
                                         @NonNull ChatClient.DirEntry entry,
                                         int fg,
                                         int muted,
                                         int rowBgColor,
                                         int accent,
                                         @NonNull View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(context, 10), dp(context, 9), dp(context, 10), dp(context, 9));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 10));
        bg.setColor(ColorUtils.setAlphaComponent(rowBgColor, 170));
        row.setBackground(bg);

        ImageView icon = new ImageView(context);
        icon.setImageResource(entry.isGitRepo ? R.drawable.ui_ic_program_git : R.drawable.ui_ic_program_files);
        icon.setImageTintList(ColorStateList.valueOf(entry.isGitRepo ? 0xFFF15A24 : muted));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(context, 18), dp(context, 18));
        iconLp.setMarginEnd(dp(context, 10));
        row.addView(icon, iconLp);

        TextView name = new TextView(context);
        name.setText(entry.name);
        name.setTextColor(fg);
        name.setTextSize(13.5f);
        name.setTypeface(Typeface.SANS_SERIF, entry.isGitRepo ? Typeface.BOLD : Typeface.NORMAL);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        ImageView chevron = new ImageView(context);
        chevron.setImageResource(R.drawable.ui_ic_chevron_right);
        chevron.setImageTintList(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 160)));
        chevron.setScaleType(ImageView.ScaleType.FIT_CENTER);
        row.addView(chevron, new LinearLayout.LayoutParams(dp(context, 16), dp(context, 16)));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(context, 5);
        row.setLayoutParams(lp);
        row.setOnClickListener(onClick);
        return row;
    }

    private static String shortDirName(@NonNull String path) {
        if ("~".equals(path) || "/".equals(path)) return path;
        String trimmed = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int slash = trimmed.lastIndexOf('/');
        return slash >= 0 && slash + 1 < trimmed.length() ? trimmed.substring(slash + 1) : trimmed;
    }

    private static String shortenHome(@NonNull String path) {
        if (path.startsWith("/home/")) {
            int second = path.indexOf('/', 6);
            if (second > 0) return "~" + path.substring(second);
            return "~";
        }
        return path;
    }

    private static void addModelChip(Context context, LinearLayout row, String label, boolean active, int accent,
                                     int shelf, int fg, int muted, View.OnClickListener onClick) {
        TextView chip = new TextView(context);
        chip.setText(label);
        chip.setTextColor(active ? accent : fg);
        chip.setTextSize(12);
        chip.setTypeface(Typeface.SANS_SERIF, active ? Typeface.BOLD : Typeface.NORMAL);
        chip.setSingleLine(true);
        chip.setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 6));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 14));
        if (active) {
            bg.setColor(ColorUtils.setAlphaComponent(accent, 34));
            bg.setStroke(dp(context, 1), accent);
        } else {
            bg.setColor(ColorUtils.setAlphaComponent(shelf, 200));
            bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
        }
        chip.setBackground(bg);
        chip.setOnClickListener(onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(context, 8));
        row.addView(chip, lp);
    }

    /** The small "+10% pace" line of an agent tile; hidden without a pace. */
    static void bindPaceLine(@Nullable TextView line, @NonNull ChatClient.AgentUsage usage,
                             @NonNull Context context) {
        if (line == null) return;
        Double pace = ChatUsagePace.paceOf(usage);
        if (pace == null) {
            line.setVisibility(View.GONE);
            return;
        }
        ChatUsagePace.Level level = ChatUsagePace.level(pace);
        line.setText(ChatUsagePace.format(pace) + " pace");
        line.setTextColor(level == ChatUsagePace.Level.BAD ? ContextCompat.getColor(context, R.color.ui_danger)
            : level == ChatUsagePace.Level.WARN ? ContextCompat.getColor(context, R.color.ui_active)
            : ContextCompat.getColor(context, R.color.ui_service_running));
        line.setVisibility(View.VISIBLE);
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
