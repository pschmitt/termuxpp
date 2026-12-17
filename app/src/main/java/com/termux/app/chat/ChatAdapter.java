package com.termux.app.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;
import com.termux.R;

import io.noties.markwon.Markwon;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.linkify.LinkifyPlugin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** RecyclerView adapter rendering normalized Chat View items with Markwon, diffs, collapsible tools, and images. */
final class ChatAdapter extends RecyclerView.Adapter<ChatAdapter.Holder> {
    interface ImageClickListener {
        void onImageClick(@NonNull String url);
    }

    private final Context context;
    private final Markwon markwon;
    private final ImageClickListener imageClickListener;
    @Nullable private ChatClient client;
    private final List<ChatModels.Item> items = new ArrayList<>();
    private final Set<String> expandedIds = new HashSet<>();

    ChatAdapter(@NonNull Context context, @NonNull ImageClickListener imageClickListener) {
        this.context = context;
        this.imageClickListener = imageClickListener;
        this.markwon = Markwon.builder(context)
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(LinkifyPlugin.create())
            .build();
        setHasStableIds(false);
    }

    void setClient(@Nullable ChatClient client) {
        this.client = client;
    }

    void submitList(@NonNull List<ChatModels.Item> next) {
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() { return items.size(); }
            @Override
            public int getNewListSize() { return next.size(); }
            @Override
            public boolean areItemsTheSame(int oldPos, int newPos) {
                return items.get(oldPos).id.equals(next.get(newPos).id);
            }
            @Override
            public boolean areContentsTheSame(int oldPos, int newPos) {
                return items.get(oldPos).contentEquals(next.get(newPos));
            }
        });
        items.clear();
        items.addAll(next);
        diff.dispatchUpdatesTo(this);
    }

    void upsert(@NonNull ChatModels.Item item) {
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i).id.equals(item.id)) {
                items.set(i, item);
                notifyItemChanged(i);
                return;
            }
        }
        items.add(item);
        notifyItemInserted(items.size() - 1);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LinearLayout container = new LinearLayout(parent.getContext());
        container.setOrientation(LinearLayout.VERTICAL);
        container.setLayoutParams(new RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new Holder(container);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        ChatModels.Item item = items.get(position);
        LinearLayout root = holder.container;
        root.removeAllViews();
        int padH = dp(14);
        int padV = dp(5);
        root.setPadding(padH, padV, padH, padV);

        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int accent = MaterialColors.getColor(root, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);
        int onAccent = MaterialColors.getColor(root, dev.pschmitt.termux.shared.R.attr.termuxUiOnPrimary);

        switch (item.kind) {
            case USER:
                bindUser(root, item, accent, onAccent);
                break;
            case ASSISTANT:
                bindAssistant(root, item, fg);
                break;
            case THINKING:
                bindThinking(root, item, muted, shelf, position);
                break;
            case TOOL_CALL:
                bindToolCall(root, item, fg, muted, shelf, position);
                break;
            case DIFF:
                bindDiff(root, item, fg, muted, shelf, position);
                break;
        }
    }

    private void bindUser(LinearLayout root, ChatModels.Item item, int accent, int onAccent) {
        root.setGravity(Gravity.END);
        LinearLayout bubble = new LinearLayout(context);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(accent);
        bubble.setBackground(bg);

        if (!item.text.isEmpty()) {
            TextView tv = new TextView(context);
            tv.setText(item.text);
            tv.setTextColor(onAccent);
            tv.setTextSize(14);
            tv.setTextIsSelectable(true);
            bubble.addView(tv);
        }
        addImageStrip(bubble, item.images, dp(8));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(dp(48));
        root.addView(bubble, lp);
    }

    private void bindAssistant(LinearLayout root, ChatModels.Item item, int fg) {
        root.setGravity(Gravity.START);
        if (!item.text.isEmpty()) {
            TextView tv = new TextView(context);
            tv.setTextColor(fg);
            tv.setTextSize(14);
            tv.setLineSpacing(0f, 1.25f);
            tv.setTextIsSelectable(true);
            markwon.setMarkdown(tv, item.text);
            root.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        addImageStrip(root, item.images, dp(8));
    }

    private void bindThinking(LinearLayout root, ChatModels.Item item, int muted, int shelf, int position) {
        root.setGravity(Gravity.START);
        boolean expanded = expandedIds.contains(item.id);
        LinearLayout card = makeCard(shelf, muted);
        TextView header = new TextView(context);
        header.setText(expanded ? "▾ Thought process" : "▸ Thought process");
        header.setTextColor(muted);
        header.setTextSize(12);
        header.setTypeface(Typeface.SANS_SERIF, Typeface.ITALIC);
        card.addView(header);

        if (expanded) {
            TextView body = new TextView(context);
            body.setText(item.text);
            body.setTextColor(muted);
            body.setTextSize(12);
            body.setPadding(0, dp(6), 0, 0);
            body.setTextIsSelectable(true);
            card.addView(body);
        }
        card.setOnClickListener(v -> toggleExpand(item.id, position));
        root.addView(card, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void bindToolCall(LinearLayout root, ChatModels.Item item, int fg, int muted, int shelf, int position) {
        root.setGravity(Gravity.START);
        boolean expanded = expandedIds.contains(item.id);
        LinearLayout card = makeCard(shelf, muted);

        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(context);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(statusColor(item.status));
        dot.setBackground(circle);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(8));
        headerRow.addView(dot, dotLp);

        TextView summary = new TextView(context);
        summary.setText((expanded ? "▾ " : "▸ ") + (item.summary != null ? item.summary : item.name));
        summary.setTextColor(fg);
        summary.setTextSize(12);
        summary.setTypeface(Typeface.MONOSPACE);
        summary.setMaxLines(expanded ? 4 : 1);
        headerRow.addView(summary, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(headerRow);

        if (expanded) {
            if (item.input != null && !item.input.isEmpty()) {
                TextView inView = codeBlock(item.input, muted);
                inView.setPadding(0, dp(6), 0, 0);
                card.addView(inView);
            }
            if (item.output != null && !item.output.isEmpty()) {
                TextView outView = codeBlock(item.output, fg);
                outView.setPadding(0, dp(6), 0, 0);
                card.addView(outView);
            }
        }
        addImageStrip(card, item.images, dp(6));
        card.setOnClickListener(v -> toggleExpand(item.id, position));
        root.addView(card, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void bindDiff(LinearLayout root, ChatModels.Item item, int fg, int muted, int shelf, int position) {
        root.setGravity(Gravity.START);
        boolean expanded = expandedIds.contains(item.id);
        LinearLayout card = makeCard(shelf, muted);

        TextView header = new TextView(context);
        header.setText((expanded ? "▾ Diff: " : "▸ Diff: ") + (item.name != null ? item.name : "file"));
        header.setTextColor(fg);
        header.setTextSize(12);
        header.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        card.addView(header);

        if (expanded || item.text.length() < 400) {
            HorizontalScrollView hsv = new HorizontalScrollView(context);
            TextView diffView = new TextView(context);
            diffView.setText(styleDiff(item.text, fg));
            diffView.setTextSize(11);
            diffView.setTypeface(Typeface.MONOSPACE);
            diffView.setPadding(0, dp(6), 0, 0);
            diffView.setTextIsSelectable(true);
            hsv.addView(diffView);
            card.addView(hsv);
        }
        card.setOnClickListener(v -> toggleExpand(item.id, position));
        root.addView(card, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void addImageStrip(LinearLayout parent, List<ChatModels.ImageRef> images, int topMargin) {
        if (images.isEmpty() || client == null) return;
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (ChatModels.ImageRef img : images) {
            ImageView iv = new ImageView(context);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setClipToOutline(true);
            GradientDrawable frame = new GradientDrawable();
            frame.setCornerRadius(dp(10));
            frame.setColor(0x22888888);
            iv.setBackground(frame);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(180), dp(120));
            lp.setMarginEnd(dp(8));
            row.addView(iv, lp);
            iv.setOnClickListener(v -> imageClickListener.onImageClick(img.url));
            client.loadBitmap(img.url, 720, new ChatClient.Callback<Bitmap>() {
                @Override
                public void onSuccess(Bitmap result) {
                    iv.setImageBitmap(result);
                }
                @Override
                public void onError(@NonNull String message) { }
            });
        }
        scroll.addView(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        parent.addView(scroll, lp);
    }

    private LinearLayout makeCard(int shelf, int borderBase) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(ColorUtils.setAlphaComponent(shelf, 210));
        bg.setStroke(dp(1), ColorUtils.setAlphaComponent(borderBase, 45));
        card.setBackground(bg);
        return card;
    }

    private TextView codeBlock(String text, int color) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(11);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        return tv;
    }

    private static CharSequence styleDiff(String diff, int defaultColor) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (String line : diff.split("\n")) {
            int start = sb.length();
            sb.append(line).append('\n');
            int end = sb.length();
            if (line.startsWith("+") && !line.startsWith("+++")) {
                sb.setSpan(new ForegroundColorSpan(0xFFA3BE8C), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(0x22A3BE8C), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (line.startsWith("-") && !line.startsWith("---")) {
                sb.setSpan(new ForegroundColorSpan(0xFFBF616A), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(0x22BF616A), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                sb.setSpan(new ForegroundColorSpan(defaultColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }

    private static int statusColor(@Nullable String status) {
        if ("error".equals(status)) return 0xFFBF616A;
        if ("ok".equals(status)) return 0xFFA3BE8C;
        return 0xFFEBCB8B;
    }

    private void toggleExpand(String id, int position) {
        if (!expandedIds.remove(id)) expandedIds.add(id);
        notifyItemChanged(position);
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final LinearLayout container;
        Holder(@NonNull LinearLayout container) {
            super(container);
            this.container = container;
        }
    }
}
