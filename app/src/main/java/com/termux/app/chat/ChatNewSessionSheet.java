package com.termux.app.chat;

import android.content.Context;
import android.graphics.Color;
import android.view.KeyEvent;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The bottom sheet that starts a conversation or a terminal: what it offers (the hosts and their agents). Its
 * content is {@link ChatNewSessionView}.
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
        /** The model it starts with when none is chosen; null when the host does not know. */
        @Nullable final String defaultModel;

        AgentOption(@NonNull String id, @NonNull String label, @NonNull String kind,
                    @NonNull String command, @NonNull String icon, @Nullable Integer color,
                    @Nullable String usageCommand) {
            this(id, label, kind, command, icon, color, usageCommand, Collections.emptyList());
        }

        AgentOption(@NonNull String id, @NonNull String label, @NonNull String kind,
                    @NonNull String command, @NonNull String icon, @Nullable Integer color,
                    @Nullable String usageCommand, @NonNull List<ChatModels.ModelOption> models) {
            this(id, label, kind, command, icon, color, usageCommand, models, null);
        }

        AgentOption(@NonNull String id, @NonNull String label, @NonNull String kind,
                    @NonNull String command, @NonNull String icon, @Nullable Integer color,
                    @Nullable String usageCommand, @NonNull List<ChatModels.ModelOption> models,
                    @Nullable String defaultModel) {
            this.models = models;
            this.defaultModel = defaultModel;
            this.id = id;
            this.label = label;
            this.kind = kind;
            this.command = command;
            this.icon = icon;
            this.color = color;
            this.usageCommand = usageCommand;
        }

        /** The name of {@link #defaultModel} as in tmux-harness's web UI ({@code defaultOption}), or null. */
        @Nullable
        String defaultModelName() {
            if (defaultModel == null || defaultModel.isEmpty()) return null;
            ChatModels.ModelOption listed = null;
            for (ChatModels.ModelOption m : models) if (listed == null && m.id.equals(defaultModel)) listed = m;
            for (ChatModels.ModelOption m : models) if (listed == null && defaultModel.equals(m.resolved)) listed = m;
            String name;
            java.util.regex.Matcher effort = java.util.regex.Pattern.compile("-(low|medium|high|xhigh)$").matcher(defaultModel);
            if (listed == null || listed.label.equals(listed.id)) {
                name = ChatHeader.modelLabel(defaultModel);
            } else if (listed.label.matches(".*\\(\\w+\\)") && effort.find()) {
                // agy lists each once per effort, and leaves the version out of some names
                name = ChatHeader.modelLabel(defaultModel, effort.group(1)) + " ("
                    + ChatHeader.effortLabel(effort.group(1)).toLowerCase(java.util.Locale.ROOT) + ")";
            } else {
                // "Opus" alone does not say which
                name = listed.resolved != null && !listed.label.matches(".*\\d.*")
                    ? ChatHeader.modelLabel(listed.resolved) : listed.label;
            }
            // Not a bracket within brackets
            return name.replaceFirst(" \\(([^)]+)\\)$", ", $1");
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

        /** A recorded conversation runs in a tmux window of the host now. */
        void onResumed(@NonNull HostOption host, @NonNull ChatModels.Session session);

        /** The tmux session of a host to open windows in; null leaves it to its daemon. */
        @Nullable String tmuxSession(@NonNull HostOption host);

        /** Open a terminal in {@code cwd} of a host, or on this phone when {@code host} is null. */
        void onTerminal(@Nullable HostOption host, @NonNull String cwd);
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
                    h.color != null ? h.color : defaultVariantColor(h.id), null, h.models, h.defaultModel));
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
                        existing != null && existing.kind.equals(kind) ? existing.models : Collections.emptyList(),
                        // Another command may name a model itself
                        existing != null && existing.command.equals(command) ? existing.defaultModel : null));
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

    @NonNull
    static android.app.Dialog show(@NonNull Context context,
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
        BottomSheetDialog dialog = ChatSheets.create(context);
        List<HostOption> hosts = resolveHosts(existingSessions, connectedHosts, activeHost, activeEndpoint, hostsJson);
        ChatNewSessionView view = new ChatNewSessionView(context, hosts, activeHost, initialClient, clientResolver,
            hostConnector, agentsJson, defaultAgent, defaultCwd, existingSessions, customAccent, listener,
            dialog::dismiss);
        dialog.setOnKeyListener((d, key, event) -> key == KeyEvent.KEYCODE_BACK
            && event.getAction() == KeyEvent.ACTION_UP && view.back());
        dialog.setOnDismissListener(d -> view.close());
        ChatSheets.show(dialog, view, 0.55f, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        return dialog;
    }
}
