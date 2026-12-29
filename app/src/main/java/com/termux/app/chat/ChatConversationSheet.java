package com.termux.app.chat;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.format.DateUtils;
import android.widget.Toast;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import com.termux.app.HostLooks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The one sheet behind the header's avatar and text: the conversation's title and host, its model and (for Claude)
 * permission mode as rows that lead to their pickers, the agent's usage inline and, when the agent runs without
 * its hooks, the note on that. The artifacts the conversation created or updated (Claude) are rows between the
 * permission mode and the usage, newest first. The pickers themselves are the model and mode sheets.
 */
final class ChatConversationSheet {
    private ChatConversationSheet() { }

    /** Artifacts shown before "Show all". */
    static final int COLLAPSED_ARTIFACTS = 5;

    /** Where the sheet reads the conversation's artifacts when they change while it is open. */
    interface LiveArtifacts {
        /** The current artifacts, or null when unknown. */
        @Nullable List<ChatModels.Artifact> current();

        /** Calls {@code onChanged} when sessions may have changed; returns the unsubscribe. */
        @NonNull Runnable subscribe(@NonNull Runnable onChanged);
    }

    /** The artifacts of {@code session} as the session hub has them. */
    @NonNull
    static LiveArtifacts hubArtifacts(@NonNull ChatModels.Session session) {
        return new LiveArtifacts() {
            @Nullable
            @Override
            public List<ChatModels.Artifact> current() {
                if (session.endpointUrl == null) return null;
                List<ChatModels.Session> live = ChatSessionHub.get().liveSessions(session.endpointUrl);
                if (live == null) return null;
                for (ChatModels.Session s : live) {
                    if (s.id.equals(session.id)) return s.artifacts;
                }
                return null;
            }

            @NonNull
            @Override
            public Runnable subscribe(@NonNull Runnable onChanged) {
                ChatSessionHub.Listener l = new ChatSessionHub.Listener() {
                    @Override
                    public void onSessionsChanged() {
                        onChanged.run();
                    }
                };
                ChatSessionHub.get().addListener(l);
                return () -> ChatSessionHub.get().removeListener(l);
            }
        };
    }

    /** {@code 42% used · $1.23}: the context share and the cost, whichever the agent reports; null with neither. */
    @Nullable
    static String contextSummary(@Nullable ChatModels.Tokens tokens) {
        if (tokens == null) return null;
        List<String> parts = new ArrayList<>();
        if (tokens.contextPercent >= 0) parts.add(tokens.contextPercent + "% used");
        else if (tokens.context > 0) parts.add(compactTokens(tokens.context) + " tokens");
        if (tokens.cost >= 0) parts.add(String.format(Locale.US, "$%.2f", tokens.cost));
        return parts.isEmpty() ? null : TextUtils.join(" \u00b7 ", parts);
    }

    /** 950, 12.3k, 102k, 1.2M. */
    static String compactTokens(long n) {
        if (n < 1000) return Long.toString(n);
        if (n < 10_000) return String.format(Locale.US, "%.1fk", n / 1000.0).replace(".0k", "k");
        if (n < 1_000_000) return (n / 1000) + "k";
        return String.format(Locale.US, "%.1fM", n / 1_000_000.0).replace(".0M", "M");
    }

    /** What the user can call the conversation, and whether it is pinned. */
    interface Labels {
        void onRename();

        void onPin(boolean pin);

        /** Whether the model has reasoning efforts to choose from. */
        default boolean hasEfforts() {
            return false;
        }

        /** The "Reasoning effort" row. */
        default void onEffort() { }

        /** Whether the conversation's host has a shelf. */
        default boolean canShelve() {
            return false;
        }

        /** The "Shelve" row. */
        default void onShelve() { }

        /** The account whose limits these are, to use a saved reset; null when that cannot be done from here. */
        @Nullable
        default ChatResetUse.Account account() {
            return null;
        }

        /** "Use one" of the saved resets. */
        default void onReset() { }

        /** The row about a move to another host; null when the conversation cannot be moved from here. */
        @Nullable
        default ChatShelf.Choice move() {
            return null;
        }
    }

    /** The views of the sheet, kept for tests. */
    static final class Content {
        /** The "Name" and "Pin" rows; null when the sheet was built without them. */
        @Nullable View nameRow;
        @Nullable View pinRow;
        /** The "Reasoning effort" row; null when neither an effort nor levels are known. */
        @Nullable View effortRow;
        final LinearLayout view;
        final View modelRow;
        @Nullable final View modeRow;
        @Nullable final View hooksNote;
        /** The "Close conversation" action; null when the sheet was built without one. */
        @Nullable View closeRow;
        /** The "Shelve" row; null when the host has no shelf. */
        @Nullable View shelveRow;
        @Nullable View moveRow;
        /** The "Search in conversation" row; null when the sheet was built without one. */
        @Nullable View searchRow;
        /** The "Artifacts" section; hidden while there are none. */
        final LinearLayout artifactsSection;
        private final LinearLayout usageSection;
        private final ChatPaceSheet.Content usage;
        private List<ChatModels.Artifact> shownArtifacts = Collections.emptyList();
        private boolean artifactsExpanded;
        private int artifactsFg;
        private int artifactsMuted;

        private Content(LinearLayout view, View modelRow, @Nullable View modeRow, @Nullable View hooksNote,
                        LinearLayout artifactsSection, LinearLayout usageSection, ChatPaceSheet.Content usage) {
            this.artifactsSection = artifactsSection;
            this.view = view;
            this.modelRow = modelRow;
            this.modeRow = modeRow;
            this.hooksNote = hooksNote;
            this.usageSection = usageSection;
            this.usage = usage;
        }

        /** Shows {@code agentUsage}; null hides the block (the daemon knows nothing of this agent). */
        void bindUsage(@Nullable ChatClient.AgentUsage agentUsage) {
            usageSection.setVisibility(agentUsage == null ? View.GONE : View.VISIBLE);
            usage.bind(agentUsage);
        }

        /** Shows {@code artifacts}, newest first; only redraws when the list differs from the one shown. */
        void bindArtifacts(@Nullable List<ChatModels.Artifact> artifacts) {
            List<ChatModels.Artifact> sorted = new ArrayList<>(artifacts != null ? artifacts : Collections.emptyList());
            sorted.sort((a, b) -> Long.compare(b.updatedAt, a.updatedAt));
            if (sorted.equals(shownArtifacts)) return;
            shownArtifacts = sorted;
            renderArtifacts();
        }

        private void renderArtifacts() {
            // The first child is the section label
            artifactsSection.removeViews(1, artifactsSection.getChildCount() - 1);
            artifactsSection.setVisibility(shownArtifacts.isEmpty() ? View.GONE : View.VISIBLE);
            Context context = artifactsSection.getContext();
            int shown = artifactsExpanded ? shownArtifacts.size()
                : Math.min(COLLAPSED_ARTIFACTS, shownArtifacts.size());
            for (int i = 0; i < shown; i++) {
                artifactsSection.addView(artifactRow(context, shownArtifacts.get(i), artifactsFg, artifactsMuted),
                    rowLp(context));
            }
            if (shown < shownArtifacts.size()) {
                artifactsSection.addView(showAllRow(context, shownArtifacts.size(), artifactsMuted, v -> {
                    artifactsExpanded = true;
                    renderArtifacts();
                }), rowLp(context));
            }
        }

        void setUsageNote(@Nullable String note) {
            usage.setNote(note);
        }
    }

    /** Builds the content of the sheet for {@code session}; {@code onModel} and {@code onMode} are the row taps. */
    @NonNull
    static Content build(@NonNull Context context, @NonNull BottomSheetDialog dialog,
                         @NonNull ChatModels.Session session, int accent, @Nullable ChatClient.AgentUsage known,
                         @NonNull Runnable onModel, @NonNull Runnable onMode) {
        return build(context, dialog, session, accent, known, onModel, onMode, null);
    }

    /**
     * Like the above; with {@code onClose}, a "Close conversation" action ends the sheet. Tapping it dismisses the
     * sheet and calls {@code onClose} with the session (what swiping its row away in the list does).
     */
    @NonNull
    static Content build(@NonNull Context context, @NonNull BottomSheetDialog dialog,
                         @NonNull ChatModels.Session session, int accent, @Nullable ChatClient.AgentUsage known,
                         @NonNull Runnable onModel, @NonNull Runnable onMode,
                         @Nullable Consumer<ChatModels.Session> onClose) {
        return build(context, dialog, session, accent, known, onModel, onMode, onClose, null);
    }

    /** Like the above; with {@code onSearch}, a row opens the search in the conversation. */
    @NonNull
    static Content build(@NonNull Context context, @NonNull BottomSheetDialog dialog,
                         @NonNull ChatModels.Session session, int accent, @Nullable ChatClient.AgentUsage known,
                         @NonNull Runnable onModel, @NonNull Runnable onMode,
                         @Nullable Consumer<ChatModels.Session> onClose, @Nullable Runnable onSearch) {
        return build(context, dialog, session, accent, known, onModel, onMode, onClose, onSearch, null);
    }

    /** Like the above; with {@code labels}, rows name and pin the conversation. */
    @NonNull
    static Content build(@NonNull Context context, @NonNull BottomSheetDialog dialog,
                         @NonNull ChatModels.Session session, int accent, @Nullable ChatClient.AgentUsage known,
                         @NonNull Runnable onModel, @NonNull Runnable onMode,
                         @Nullable Consumer<ChatModels.Session> onClose, @Nullable Runnable onSearch,
                         @Nullable Labels labels) {
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        int warn = ContextCompat.getColor(context, R.color.ui_active);
        LinearLayout sheet = ChatModeSheet.frame(context, dialog);
        NestedScrollView scroll = new NestedScrollView(context);
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(context);
        title.setText(session.displayName());
        title.setTextColor(fg);
        title.setTextSize(18);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        body.addView(title);
        TextView hostLine = new TextView(context);
        StringBuilder host = new StringBuilder();
        if (session.host != null && !session.host.isEmpty()) host.append(session.host).append(" · ");
        host.append(session.agentLabel());
        if (!session.windowName.isEmpty() && !session.windowName.equals(session.displayName())) {
            host.append(" · ").append(session.windowName);
        }
        hostLine.setText(host);
        hostLine.setTextColor(muted);
        hostLine.setTextSize(13);
        hostLine.setSingleLine();
        hostLine.setEllipsize(TextUtils.TruncateAt.END);
        hostLine.setPadding(0, dp(context, 2), 0, dp(context, 12));
        if (session.host != null && !session.host.isEmpty()) HostLooks.before(hostLine, session.host, muted, 15);
        body.addView(hostLine);

        View searchRow = null;
        if (onSearch != null) {
            searchRow = row(context, R.drawable.ui_ic_search, "Search", "Find text in this conversation", muted, fg, muted, v -> {
                dialog.dismiss();
                onSearch.run();
            });
            body.addView(searchRow, rowLp(context));
        }

        View nameRow = null;
        View pinRow = null;
        if (labels != null) {
            nameRow = row(context, R.drawable.ui_ic_edit, session.renamed ? "Your name for it" : "Name",
                session.displayName(), muted, fg, muted, v -> {
                    dialog.dismiss();
                    labels.onRename();
                });
            body.addView(nameRow, rowLp(context));
            pinRow = row(context, R.drawable.ui_ic_pin, session.pinned ? "Pinned" : "Pin",
                session.pinned ? "Unpin it from the top of the list" : "Keep it at the top of the list",
                session.pinned ? accent : muted, fg, muted, v -> {
                    dialog.dismiss();
                    labels.onPin(!session.pinned);
                });
            body.addView(pinRow, rowLp(context));
        }

        String modelValue = session.model != null && !session.model.isEmpty()
            ? ChatHeader.modelLabel(session.model, session.effort) : "Not reported";
        View modelRow = row(context, R.drawable.ui_ic_lightbulb, "Model", modelValue, muted, fg, muted, v -> {
            dialog.dismiss();
            onModel.run();
        });
        body.addView(modelRow, rowLp(context));

        boolean levels = labels != null && labels.hasEfforts();
        String effort = levels ? ChatEffort.now(session) : session.effort;
        View effortRow = null;
        if (levels || effort != null && !effort.isEmpty()) {
            effortRow = row(context, R.drawable.ui_ic_tool_brain, "Reasoning effort",
                effort != null && !effort.isEmpty() ? ChatHeader.effortLabel(effort) : "Not reported", muted, fg, muted,
                levels ? v -> {
                    dialog.dismiss();
                    labels.onEffort();
                } : null);
            body.addView(effortRow, rowLp(context));
        }

        ChatPermissionMode mode = ChatPermissionMode.fromId(session.permissionMode);
        View modeRow = null;
        if (mode != null) {
            int tint = mode.warning ? warn : mode == ChatPermissionMode.DEFAULT ? muted : accent;
            modeRow = row(context, mode.icon, "Permission mode", mode.title, tint, fg, muted, v -> {
                dialog.dismiss();
                onMode.run();
            });
            // Only Claude has a mode to switch (Shift-Tab); Codex's approval policy and sandbox, and
            // OpenCode's plan agent, are shown as the mode they amount to
            if (!"claude".equals(session.agent)) {
                modeRow.setOnClickListener(null);
                modeRow.setClickable(false);
            }
            body.addView(modeRow, rowLp(context));
        }

        // What the daemon knows of the window and the cost, for every agent that says (read-only)
        String contextValue = contextSummary(session.tokens);
        if (contextValue != null) {
            body.addView(row(context, R.drawable.ui_ic_speed, "Context", contextValue, muted, fg, muted, null),
                rowLp(context));
        }

        LinearLayout artifactsSection = new LinearLayout(context);
        artifactsSection.setOrientation(LinearLayout.VERTICAL);
        artifactsSection.addView(sectionLabel(context, "Artifacts", muted));
        artifactsSection.setVisibility(View.GONE);
        body.addView(artifactsSection);

        LinearLayout usageSection = new LinearLayout(context);
        usageSection.setOrientation(LinearLayout.VERTICAL);
        usageSection.addView(sectionLabel(context, "Usage", muted));
        ChatPaceSheet.Content usage = ChatPaceSheet.Content.inline(context);
        usageSection.addView(usage.view);
        ChatResetUse.Account account = labels != null ? labels.account() : null;
        if (account != null) usage.setAccount(account, () -> {
            dialog.dismiss();
            labels.onReset();
        });
        body.addView(usageSection);

        View hooks = null;
        if ("missing".equals(session.hooks)) {
            hooks = ChatModeSheet.hooksNote(context, muted, warn);
            body.addView(hooks);
        }
        View shelveRow = null;
        if (labels != null && labels.canShelve()) {
            shelveRow = row(context, R.drawable.ui_ic_archive, context.getString(R.string.ui_shelf_shelve),
                context.getString(R.string.ui_shelf_shelve_detail), muted, fg, muted, v -> {
                    dialog.dismiss();
                    labels.onShelve();
                });
            LinearLayout.LayoutParams lp = rowLp(context);
            lp.topMargin = dp(context, 16);
            body.addView(shelveRow, lp);
        }
        View moveRow = null;
        ChatShelf.Choice move = labels != null ? labels.move() : null;
        if (move != null) {
            moveRow = row(context, move.icon, context.getString(move.label),
                move.label == R.string.ui_move ? context.getString(R.string.ui_move_detail) : "", muted, fg, muted, v -> {
                dialog.dismiss();
                move.action.run();
            });
            LinearLayout.LayoutParams lp = rowLp(context);
            if (shelveRow == null) lp.topMargin = dp(context, 16);
            body.addView(moveRow, lp);
        }
        View closeRow = null;
        if (onClose != null) {
            closeRow = closeRow(context, v -> {
                dialog.dismiss();
                onClose.accept(session);
            });
            LinearLayout.LayoutParams lp = rowLp(context);
            if (shelveRow == null && moveRow == null) lp.topMargin = dp(context, 16);
            body.addView(closeRow, lp);
        }
        Content content = new Content(sheet, modelRow, modeRow, hooks, artifactsSection, usageSection, usage);
        content.closeRow = closeRow;
        content.shelveRow = shelveRow;
        content.moveRow = moveRow;
        content.searchRow = searchRow;
        content.nameRow = nameRow;
        content.pinRow = pinRow;
        content.effortRow = effortRow;
        content.artifactsFg = fg;
        content.artifactsMuted = muted;
        content.bindArtifacts(session.artifacts);
        content.bindUsage(known);
        return content;
    }

    /** Opens the sheet; the usage shown is {@code known} at once and then what {@code fetcher} brings. */
    static void show(@NonNull Context context, @NonNull ChatModels.Session session, int accent,
                     @Nullable ChatClient.AgentUsage known, @NonNull ChatPaceSheet.Fetcher fetcher,
                     @NonNull Consumer<Map<String, ChatClient.AgentUsage>> onFresh,
                     @NonNull Runnable onModel, @NonNull Runnable onMode) {
        show(context, session, accent, known, fetcher, onFresh, onModel, onMode, null);
    }

    /** Like the above; {@code live} keeps the artifacts current while the sheet is open. */
    static void show(@NonNull Context context, @NonNull ChatModels.Session session, int accent,
                     @Nullable ChatClient.AgentUsage known, @NonNull ChatPaceSheet.Fetcher fetcher,
                     @NonNull Consumer<Map<String, ChatClient.AgentUsage>> onFresh,
                     @NonNull Runnable onModel, @NonNull Runnable onMode, @Nullable LiveArtifacts live) {
        show(context, session, accent, known, fetcher, onFresh, onModel, onMode, live, null);
    }

    /** Like the above; {@code onClose} runs when "Close conversation" is tapped (after the sheet is dismissed). */
    static void show(@NonNull Context context, @NonNull ChatModels.Session session, int accent,
                     @Nullable ChatClient.AgentUsage known, @NonNull ChatPaceSheet.Fetcher fetcher,
                     @NonNull Consumer<Map<String, ChatClient.AgentUsage>> onFresh,
                     @NonNull Runnable onModel, @NonNull Runnable onMode, @Nullable LiveArtifacts live,
                     @Nullable Consumer<ChatModels.Session> onClose) {
        show(context, session, accent, known, fetcher, onFresh, onModel, onMode, live, onClose, null, null);
    }

    /** Like the above; {@code onSearch} runs when "Search in conversation" is tapped. */
    static void show(@NonNull Context context, @NonNull ChatModels.Session session, int accent,
                     @Nullable ChatClient.AgentUsage known, @NonNull ChatPaceSheet.Fetcher fetcher,
                     @NonNull Consumer<Map<String, ChatClient.AgentUsage>> onFresh,
                     @NonNull Runnable onModel, @NonNull Runnable onMode, @Nullable LiveArtifacts live,
                     @Nullable Consumer<ChatModels.Session> onClose, @Nullable Runnable onSearch,
                     @Nullable Labels labels) {
        BottomSheetDialog dialog = ChatSheets.create(context);
        Content content = build(context, dialog, session, accent, known, onModel, onMode, onClose, onSearch, labels);
        if (live != null) {
            List<ChatModels.Artifact> now = live.current();
            if (now != null) content.bindArtifacts(now);
            Runnable unsubscribe = live.subscribe(() -> {
                List<ChatModels.Artifact> latest = live.current();
                if (latest != null && dialog.isShowing()) content.bindArtifacts(latest);
            });
            dialog.setOnDismissListener(d -> unsubscribe.run());
        }
        ChatSheets.show(dialog, content.view, 0.5f, ViewGroup.LayoutParams.WRAP_CONTENT, false);
        String agentId = session.agentVariant();
        fetcher.fetch(new ChatClient.Callback<Map<String, ChatClient.AgentUsage>>() {
            @Override
            public void onSuccess(Map<String, ChatClient.AgentUsage> all) {
                onFresh.accept(all);
                if (!dialog.isShowing()) return;
                content.bindUsage(all.get(agentId));
                content.setUsageNote(null);
            }

            @Override
            public void onError(@NonNull String message) {
                // The known numbers stay; a block that has none stays hidden
            }
        });
    }

    /** The destructive action at the bottom: a tonal row with a close icon, red text, 52dp at least. */
    @NonNull
    private static View closeRow(@NonNull Context context, @NonNull View.OnClickListener click) {
        int red = ChatNoticeCard.ERROR_COLOR;
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER);
        row.setMinimumHeight(dp(context, 52));
        row.setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8));
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(dp(context, 14));
        fill.setColor(ColorUtils.setAlphaComponent(red, 31));
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(context, 14));
        mask.setColor(Color.BLACK);
        row.setBackground(new LayerDrawable(new android.graphics.drawable.Drawable[] {fill,
            new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(red, 70)), null, mask)}));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(click);
        row.setContentDescription("Close conversation");
        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.ui_ic_close);
        icon.setImageTintList(ColorStateList.valueOf(red));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20));
        iconLp.setMarginEnd(dp(context, 10));
        row.addView(icon, iconLp);
        TextView text = new TextView(context);
        text.setText("Close conversation");
        text.setTextColor(red);
        text.setTextSize(15);
        text.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        row.addView(text);
        return row;
    }

    @NonNull
    private static LinearLayout.LayoutParams rowLp(@NonNull Context context) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(context, 8);
        return lp;
    }

    @NonNull
    private static TextView sectionLabel(@NonNull Context context, @NonNull String text, int muted) {
        TextView label = new TextView(context);
        label.setText(text);
        label.setTextColor(muted);
        label.setTextSize(12);
        label.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        label.setAllCaps(true);
        label.setLetterSpacing(0.05f);
        label.setPadding(dp(context, 4), dp(context, 12), 0, dp(context, 6));
        return label;
    }

    @NonNull
    private static GradientDrawable cardFill(@NonNull Context context, int muted) {
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(dp(context, 14));
        fill.setColor(ColorUtils.setAlphaComponent(muted, 26));
        return fill;
    }

    private static void cardBackground(@NonNull View row, int muted) {
        Context context = row.getContext();
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(context, 14));
        mask.setColor(Color.BLACK);
        row.setBackground(new LayerDrawable(new android.graphics.drawable.Drawable[] {cardFill(context, muted),
            new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 70)), null, mask)}));
    }

    /** "Design · updated 12 minutes ago": the kind (when known), then created or updated, relative to now. */
    @NonNull
    static String artifactSubtitle(@NonNull ChatModels.Artifact a, long now) {
        StringBuilder sb = new StringBuilder();
        if (a.kind != null) sb.append(a.kind).append(" · ");
        sb.append(a.created ? "created " : "updated ");
        sb.append(a.updatedAt > 0
            ? DateUtils.getRelativeTimeSpanString(a.updatedAt, now, DateUtils.MINUTE_IN_MILLIS).toString()
                .toLowerCase(Locale.ROOT)
            : "earlier");
        return sb.toString();
    }

    @DrawableRes
    static int artifactIcon(@NonNull ChatModels.Artifact a) {
        String kind = a.kind != null ? a.kind.toLowerCase(Locale.ROOT) : "";
        return kind.contains("design") || kind.contains("canvas") ? R.drawable.ui_ic_palette
            : R.drawable.ui_ic_article;
    }

    /** One artifact: tap opens its link, long press copies it. */
    @NonNull
    private static View artifactRow(@NonNull Context context, @NonNull ChatModels.Artifact a, int fg, int muted) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(context, 56));
        row.setPadding(dp(context, 14), dp(context, 8), dp(context, 10), dp(context, 8));
        cardBackground(row, muted);
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> {
            Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(a.url));
            if (!(context instanceof Activity)) view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(view);
            } catch (ActivityNotFoundException e) {
                Toast.makeText(context, "No app can open this link", Toast.LENGTH_SHORT).show();
            }
        });
        row.setOnLongClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Artifact link", a.url));
            Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show();
            return true;
        });
        row.setContentDescription("Artifact: " + a.title);

        ImageView lead = new ImageView(context);
        lead.setImageResource(artifactIcon(a));
        lead.setImageTintList(ColorStateList.valueOf(muted));
        LinearLayout.LayoutParams leadLp = new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22));
        leadLp.setMarginEnd(dp(context, 14));
        row.addView(lead, leadLp);

        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(context);
        name.setText(a.title);
        name.setTextColor(fg);
        name.setTextSize(16);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name);
        TextView sub = new TextView(context);
        sub.setText(artifactSubtitle(a, System.currentTimeMillis()));
        sub.setTextColor(muted);
        sub.setTextSize(13);
        sub.setSingleLine();
        sub.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(sub);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        ImageView open = new ImageView(context);
        open.setImageResource(R.drawable.ui_ic_open_in_new);
        open.setImageTintList(ColorStateList.valueOf(muted));
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20));
        openLp.setMarginStart(dp(context, 8));
        openLp.setMarginEnd(dp(context, 2));
        row.addView(open, openLp);
        return row;
    }

    @NonNull
    private static View showAllRow(@NonNull Context context, int count, int muted, @NonNull View.OnClickListener click) {
        TextView row = new TextView(context);
        row.setText("Show all " + count);
        row.setTextColor(muted);
        row.setTextSize(14);
        row.setGravity(Gravity.CENTER);
        row.setMinimumHeight(dp(context, 56));
        cardBackground(row, muted);
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(click);
        return row;
    }

    /** A tappable row, at least 48dp tall: icon, label over value, chevron. */
    @NonNull
    private static View row(@NonNull Context context, @DrawableRes int icon, @NonNull String label,
                            @NonNull String value, int iconTint, int fg, int muted, @Nullable View.OnClickListener click) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(context, 56));
        row.setPadding(dp(context, 14), dp(context, 8), dp(context, 10), dp(context, 8));
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(dp(context, 14));
        fill.setColor(ColorUtils.setAlphaComponent(muted, 26));
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(context, 14));
        mask.setColor(Color.BLACK);
        row.setBackground(new LayerDrawable(new android.graphics.drawable.Drawable[] {fill,
            new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 70)), null, mask)}));
        // No click: an information row, without ripple or chevron
        if (click != null) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(click);
        }
        row.setContentDescription(label + ": " + value);

        ImageView lead = new ImageView(context);
        lead.setImageResource(icon);
        lead.setImageTintList(ColorStateList.valueOf(iconTint));
        LinearLayout.LayoutParams leadLp = new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22));
        leadLp.setMarginEnd(dp(context, 14));
        row.addView(lead, leadLp);

        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(context);
        name.setText(label);
        name.setTextColor(muted);
        name.setTextSize(12);
        col.addView(name);
        TextView val = new TextView(context);
        val.setText(value);
        val.setTextColor(fg);
        val.setTextSize(15);
        val.setSingleLine();
        val.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(val);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        ImageView chevron = new ImageView(context);
        chevron.setImageResource(R.drawable.ui_ic_chevron_end);
        chevron.setImageTintList(ColorStateList.valueOf(muted));
        chevron.setVisibility(click == null ? View.GONE : View.VISIBLE);
        row.addView(chevron, new LinearLayout.LayoutParams(dp(context, 24), dp(context, 24)));
        return row;
    }

    private static int dp(@NonNull Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
