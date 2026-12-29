package com.termux.app.chat;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.ReplacementSpan;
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
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;
import com.termux.R;

import org.commonmark.node.Code;

import io.noties.markwon.AbstractMarkwonPlugin;
import io.noties.markwon.Markwon;
import io.noties.markwon.MarkwonConfiguration;
import io.noties.markwon.MarkwonSpansFactory;
import io.noties.markwon.core.MarkwonTheme;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.linkify.LinkifyPlugin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RecyclerView adapter rendering normalized Chat View items with Markwon, inline images,
 * and Claude-app-style compact collapsible activity groups for consecutive tool/thinking/diff steps.
 */
final class ChatAdapter extends RecyclerView.Adapter<ChatAdapter.Holder> {
    interface ImageClickListener {
        void onImageClick(@NonNull List<String> allImageUrls, int index);
    }

    /** A tap on an image of a prompt the agent has not recorded yet: only the phone has it. */
    interface OwnImageClickListener {
        void onOwnImageClick(@NonNull String itemId, int index);
    }

    interface FileClickListener {
        void onFileClick(@NonNull String pathOrUrl);
    }

    /** What the menu of a message, the buttons under an answer and the selection toolbar do beyond copying. */
    interface MessageListener {
        /** Quote {@code text} in the composer. */
        void onQuote(@NonNull String text);

        void onShare(@NonNull String text);

        /** Go back to your prompt {@code itemId}: a new conversation up to it, with its text to change. */
        void onEdit(@NonNull String itemId, @NonNull String text);

        /** Keep your prompt for the start of other conversations. */
        default void onSavePrompt(@NonNull String text) { }
    }

    /** A tap on the line under a prompt that did not reach the agent. */
    interface FailedPromptListener {
        void onFailedPrompt(@NonNull View anchor, @NonNull String itemId, @NonNull String text,
                            @NonNull SendFailure failure);

        /** Its "Send again" button. */
        default void onRetryPrompt(@NonNull String itemId, @NonNull String text) { }

        /** Its trash button. */
        default void onDeletePrompt(@NonNull String itemId, @NonNull String text) { }
    }

    /** Why a prompt sent from here did not reach the agent. */
    static final class SendFailure {
        @NonNull final String reason;
        /** No answer came, which is not a refusal: the prompt may still arrive. */
        final boolean unsure;
        /** It never left the phone and goes out by itself when the connection is back. */
        final boolean waiting;

        SendFailure(@NonNull String reason, boolean unsure) {
            this(reason, unsure, false);
        }

        SendFailure(@NonNull String reason, boolean unsure, boolean waiting) {
            this.reason = reason;
            this.unsure = unsure;
            this.waiting = waiting;
        }

        @NonNull
        String label() {
            return waiting ? "Waiting for the connection" : unsure ? "May not have arrived" : "Could not be sent";
        }
    }

    private static final class DisplayRow {
        final String id;
        @Nullable final ChatModels.Item single;
        @Nullable final List<ChatModels.Item> activity;
        /** The line left by an answered question or approval; neither of the other two. */
        @Nullable final String summary;

        private DisplayRow(String id, @Nullable ChatModels.Item single, @Nullable List<ChatModels.Item> activity) {
            this(id, single, activity, null);
        }

        private DisplayRow(String id, @Nullable ChatModels.Item single, @Nullable List<ChatModels.Item> activity,
                           @Nullable String summary) {
            this.id = id;
            this.single = single;
            this.activity = activity;
            this.summary = summary;
        }

        static DisplayRow summary(String id, String text) {
            return new DisplayRow(id, null, null, text);
        }

        static DisplayRow single(ChatModels.Item item) {
            return new DisplayRow(item.id, item, null);
        }

        static DisplayRow activity(List<ChatModels.Item> items) {
            return new DisplayRow("grp:" + items.get(0).id, null, items);
        }
    }

    private final Context context;
    private final Markwon markwon;
    private final ImageClickListener imageClickListener;
    private final FileClickListener fileClickListener;
    @Nullable private ChatClient client;
    @Nullable private ChatFullItems fullItems;
    @Nullable private Typeface proseTypeface;
    private float fontSizeSp = 16f;
    @Nullable private Integer customAccentColor;
    @Nullable private Integer customUserBubbleColor;
    @Nullable private Integer customUserTextColor;
    private final List<ChatModels.Item> rawItems = new ArrayList<>();
    private final List<DisplayRow> rows = new ArrayList<>();
    private final Set<String> expandedIds = new HashSet<>();
    private static final int TYPE_ROW = 0;
    private static final int TYPE_WORKING = 1;
    private static final int TYPE_CARD = 2;
    /** The open question or approval: the row after the last message, before the "working" row. */
    @Nullable private ChatQuestionModel card;
    @Nullable private ChatQuestionCard.Listener cardListener;

    /** An answered question: its line stays after the item that was last when it was answered. */
    private static final class Summary {
        final String id;
        @Nullable final String afterItemId;
        final String text;

        Summary(String id, @Nullable String afterItemId, String text) {
            this.id = id;
            this.afterItemId = afterItemId;
            this.text = text;
        }
    }

    /** The url prefix of an optimistic prompt's own images, drawn from {@link #localImages}. */
    private static final String LOCAL_IMAGE = "local:";
    /** Prompts sent from here per conversation that the agent has not recorded yet, oldest first. */
    private final Map<String, List<ChatModels.Item>> pendingBySession = new java.util.HashMap<>();
    private List<ChatModels.Item> pending = new ArrayList<>();
    /** The host's image urls a sent prompt's own images were adopted as, by the prompt's local id. */
    private final Map<String, List<String>> adoptedUrls = new java.util.HashMap<>();
    /** The phone's copies of the images of optimistic prompts, by item id. */
    private final Map<String, List<Bitmap>> localImages = new java.util.HashMap<>();
    /** The names of the files without a picture that an optimistic prompt goes with, by its id. */
    private final Map<String, List<String>> localFiles = new java.util.HashMap<>();
    /** Prompts sent from here that did not reach the agent, by their bubble's id. */
    private final Map<String, SendFailure> failures = new java.util.HashMap<>();
    /** The id prefix of a queued prompt that has no bubble of its own here: sent elsewhere, or by an earlier app. */
    private static final String FROM_QUEUE = "optimistic-queue-";
    /** How long a prompt that left the queue is kept while the agent's record of it has not come. */
    static final long QUEUE_GRACE_MS = 10_000L;
    /**
     * The bubbles of the prompts in the agent's queue: 0, or once one left the queue, when it goes if nothing
     * records it (uptime). They stay at the end of the conversation.
     */
    private final Map<String, Long> inQueue = new java.util.HashMap<>();
    /**
     * Queued prompts that the agent's record replaced before the daemon told that they left the queue, with
     * the time: until it does, its queue still names them, and they would show twice.
     */
    private final List<android.util.Pair<Long, ChatModels.Item>> takenEarly = new ArrayList<>();
    /** The daemon tells what is queued. Otherwise {@link #queued} stands for every bubble not recorded yet. */
    private boolean queueKnown;
    /** The last item of the conversation when a prompt was sent: what records it comes later. */
    private final Map<String, String> sentAfter = new java.util.HashMap<>();
    /** The user's messages that came last, with their time: a queued prompt may be recorded before it is unlisted. */
    private final java.util.ArrayDeque<android.util.Pair<Long, ChatModels.Item>> arrived = new java.util.ArrayDeque<>();
    /** What the last state frame said can be taken back; {@link #setQueue} finds the bubbles it is about. */
    @Nullable private ChatTakeBack takeBack;
    /** The ids by which single prompts can be taken back, by their bubble. */
    private Map<String, String> takeIds = new java.util.HashMap<>();
    /** The bubble with the button for all of them, the last one, and how many they are. */
    @Nullable private String takeAllOn;
    private int takeAllCount;
    /** An answer to taking some back is awaited. */
    private boolean taking;
    @Nullable private TakeBackListener takeBackListener;
    private final android.os.Handler queueHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    @Nullable private FailedPromptListener failedPromptListener;
    @Nullable private OwnImageClickListener ownImageClickListener;

    void setOwnImageClickListener(@Nullable OwnImageClickListener listener) {
        ownImageClickListener = listener;
    }

    /**
     * Whether the conversation ends with the agent's own word that its usage limit is reached (nothing the agent
     * recorded from the user after it): the card above the composer would only repeat it.
     */
    boolean endsWithUsageLimit() {
        for (int i = rawItems.size() - 1; i >= 0; i--) {
            ChatModels.Item item = rawItems.get(i);
            if (item.id.startsWith("optimistic-")) continue;
            if (item.kind == ChatModels.Kind.USER) return false;
            if (item.isAgentError() && ChatErrorCard.isUsageLimit(item.errorCode, item.text)) return true;
        }
        return false;
    }

    @Nullable private MessageListener messageListener;

    void setMessageListener(@Nullable MessageListener listener) {
        this.messageListener = listener;
    }

    /** What the search in the conversation looks for, and the message it stands on. */
    @Nullable private Pattern searchPattern;
    @Nullable private String searchAt;

    void setSearch(@Nullable Pattern pattern, @Nullable String itemId) {
        boolean same = pattern == null ? searchPattern == null
            : searchPattern != null && pattern.pattern().equals(searchPattern.pattern());
        String before = searchAt;
        if (same && java.util.Objects.equals(before, itemId)) return;
        searchPattern = pattern;
        searchAt = itemId;
        if (same) {
            if (before != null) notifyRow(before);
            if (itemId != null) notifyRow(itemId);
        } else {
            notifyDataSetChanged();
        }
    }

    private void markSearch(@NonNull TextView tv, @NonNull ChatModels.Item item) {
        ChatSearch.mark(tv, searchPattern, item.id.equals(searchAt) ? 0xB3FF9800 : 0x59FFC107);
    }

    /** The row whose buttons stand at the end of the conversation, and whether it has them now. */
    @Nullable private String lastAnswer;
    private boolean lastAnswerActions;

    /** An answer has buttons (copy, quote, share) when its turn is over: a prompt of yours follows, or nothing. */
    private boolean showsActions(int position) {
        ChatModels.Item item = rows.get(position).single;
        if (item == null || item.kind != ChatModels.Kind.ASSISTANT || item.text.trim().isEmpty()) return false;
        ChatModels.Item next = null;
        if (position + 1 < rows.size()) {
            next = rows.get(position + 1).single;
            if (next == null) return false;
        }
        if (next == null || staysLast(next)) return !"working".equals(agentState);
        return next.kind == ChatModels.Kind.USER || next.kind == ChatModels.Kind.SHELL;
    }

    /** Redraws the last answer when its buttons come or go. */
    private void syncAnswerActions() {
        int at = -1;
        for (int i = rows.size() - 1; i >= 0 && at < 0; i--) {
            ChatModels.Item item = rows.get(i).single;
            if (item != null && item.kind == ChatModels.Kind.ASSISTANT) at = i;
        }
        String id = at < 0 ? null : rows.get(at).id;
        boolean shows = at >= 0 && showsActions(at);
        String before = lastAnswer;
        boolean had = lastAnswerActions;
        lastAnswer = id;
        lastAnswerActions = shows;
        if (java.util.Objects.equals(before, id)) {
            if (had != shows && at >= 0) notifyItemChanged(at);
        } else if (before != null && had) {
            // Another answer came after it
            int old = positionOfRow(before);
            if (old >= 0) notifyItemChanged(old);
        }
    }

    /** The text of the last answer, or null when the conversation does not end with one. */
    @Nullable
    String lastAnswerText() {
        for (int i = rawItems.size() - 1; i >= 0; i--) {
            ChatModels.Item item = rawItems.get(i);
            if (item.kind == ChatModels.Kind.ASSISTANT && !item.text.trim().isEmpty()) return item.text;
            if (item.kind == ChatModels.Kind.USER && !item.id.startsWith("optimistic-")) return null;
        }
        return null;
    }

    void setFailedPromptListener(@Nullable FailedPromptListener listener) {
        failedPromptListener = listener;
    }

    /**
     * Marks the newest optimistic bubble of {@code text} (any, when null or empty) as not delivered: a small line
     * under it says so instead of a card over the conversation. Returns its id, or null when there is none.
     */
    @Nullable
    String markLastOptimisticFailed(@Nullable String text, @NonNull String reason, boolean unsure) {
        String target = text != null ? text.trim() : null;
        for (int i = rawItems.size() - 1; i >= 0; i--) {
            ChatModels.Item item = rawItems.get(i);
            if (!item.id.startsWith("optimistic-") || item.id.startsWith(FROM_QUEUE)) continue;
            if (target == null || target.isEmpty() || item.text.trim().equals(target)) {
                SendFailure old = failures.get(item.id);
                // A refusal is not softened by a later "no answer yet"
                if (old != null && !old.unsure && unsure) return item.id;
                failures.put(item.id, new SendFailure(reason, unsure));
                notifyRow(item.id);
                return item.id;
            }
        }
        return null;
    }

    /** Sets what the line under the optimistic bubble {@code id} says; null takes it away. */
    void setFailure(@NonNull String id, @Nullable SendFailure failure) {
        if (failure == null) failures.remove(id); else failures.put(id, failure);
        notifyRow(id);
    }

    /** Removes the optimistic bubble {@code id} (a failed prompt deleted, edited or sent again). */
    void removeOptimistic(@NonNull String id) {
        for (int i = rawItems.size() - 1; i >= 0; i--) {
            ChatModels.Item item = rawItems.get(i);
            if (!item.id.equals(id)) continue;
            rawItems.remove(i);
            pending.remove(item);
            localImages.remove(id);
            forget(id);
            rebuildRows();
            notifyDataSetChanged();
            refreshWorking();
            return;
        }
    }

    @Nullable
    SendFailure failureOf(@NonNull String id) {
        return failures.get(id);
    }

    /** The phone's own copies of an optimistic bubble's images (empty when none). */
    @NonNull
    List<Bitmap> ownImagesOf(@NonNull String id) {
        List<Bitmap> own = localImages.get(id);
        return own != null ? new ArrayList<>(own) : new ArrayList<>();
    }

    private void notifyRow(@NonNull String id) {
        for (int r = rows.size() - 1; r >= 0; r--) {
            if (id.equals(rows.get(r).id)) {
                notifyItemChanged(r);
                return;
            }
        }
        notifyDataSetChanged();
    }

    /** Answer lines per conversation: each stays in the conversation it was answered in. */
    private final java.util.Map<String, List<Summary>> summariesBySession = new java.util.HashMap<>();
    private List<Summary> summaries = new ArrayList<>();
    private int summarySeq;
    /** The agent's state and whether its dialog is open: they decide the "working" row at the end of the list. */
    @Nullable private String agentState;
    private boolean agentDialogOpen;
    /** The row at the end of the list while the agent works; null otherwise. */
    @Nullable private ChatWorkingIndicator.Model working;
    /** When the row appeared, for a turn the transcript has no start time for. */
    private long workingSeenAtMs;
    private long agentStateSinceMs;
    @Nullable private ChatWorkingIndicator.Row workingRow;
    /** The foreground command can go to the background: the working row has the button for it. */
    private boolean canBackground;
    /** The agent compacts the conversation, and when the app saw it begin (0 when it does not). */
    private long compactingSinceMs;
    @Nullable private ChatWorkingIndicator.RunListener runListener;

    /** The [Image #N] chips of user messages; their thumbnails come over the current client. */
    private final ChatChips chips;
    /** Where chip thumbnails come from instead of the client (tests). */
    @Nullable private ChatChips.Thumbs chipThumbs;

    ChatAdapter(@NonNull Context context,
                @NonNull ImageClickListener imageClickListener,
                @NonNull FileClickListener fileClickListener) {
        this.context = context;
        this.chips = new ChatChips(context, (id, cb) -> {
            if (chipThumbs != null) {
                chipThumbs.load(id, cb);
                return;
            }
            ChatClient c = client;
            if (c == null) cb.onError("no client");
            else c.loadBitmap("/v1/images/" + id, 160, cb);
        });
        this.imageClickListener = imageClickListener;
        this.fileClickListener = fileClickListener;
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int codeFg = 0xFF7AA2F7;
        int codeBg = 0x267AA2F7;
        float pillRadius = dp(5);
        float pillPadH = dp(4);
        this.markwon = Markwon.builder(context)
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(LinkifyPlugin.create())
            .usePlugin(new AbstractMarkwonPlugin() {
                @Override
                public void configureTheme(@NonNull MarkwonTheme.Builder builder) {
                    builder
                        .codeTextColor(codeFg)
                        .codeBackgroundColor(Color.TRANSPARENT)
                        .codeBlockBackgroundColor(ColorUtils.setAlphaComponent(shelf, 210))
                        .codeBlockMargin(dp(10))
                        .linkColor(codeFg)
                        .bulletWidth(dp(5))
                        .blockMargin(dp(18));
                }

                @Override
                public void configureSpansFactory(@NonNull MarkwonSpansFactory.Builder builder) {
                    builder.setFactory(Code.class, (configuration, props) ->
                        new InlineCodePillSpan(codeBg, codeFg, pillRadius, pillPadH));
                }

                @Override
                public void configureConfiguration(@NonNull MarkwonConfiguration.Builder builder) {
                    builder.linkResolver((view, link) -> openLink(link));
                }
            })
            .build();
        setHasStableIds(false);
    }

    /** A tapped link: a file on the host opens its preview, anything else the app the link belongs to. */
    private void openLink(@NonNull String link) {
        if (isRemoteFileLink(link)) {
            fileClickListener.onFileClick(link);
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(link));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Exception ignored) { }
    }

    /**
     * The links of a prompt the user sent, underlined and tappable like the agent's: web addresses and
     * absolute file paths on the host (which open the file preview).
     */
    @NonNull
    CharSequence linkifyPrompt(@NonNull CharSequence text) {
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(text);
        List<int[]> ranges = new ArrayList<>();
        List<String> targets = new ArrayList<>();
        Matcher web = android.util.Patterns.WEB_URL.matcher(sb);
        while (web.find()) {
            String url = web.group();
            // Only real links: a scheme or "www.", not every dotted word
            if (!url.matches("(?i)^(https?://|www\\.).*")) continue;
            ranges.add(new int[]{web.start(), web.end()});
            targets.add(url.regionMatches(true, 0, "www.", 0, 4) ? "https://" + url : url);
        }
        Matcher path = BARE_ABS_FILE_PATH.matcher(sb);
        while (path.find()) {
            boolean inside = false;
            for (int[] r : ranges) inside |= path.start(1) >= r[0] && path.start(1) < r[1];
            if (inside) continue;
            ranges.add(new int[]{path.start(1), path.end(1)});
            targets.add("file://" + path.group(1));
        }
        for (int i = 0; i < ranges.size(); i++) {
            String target = targets.get(i);
            sb.setSpan(new android.text.style.ClickableSpan() {
                @Override
                public void onClick(@NonNull View widget) {
                    openLink(target);
                }

                @Override
                public void updateDrawState(@NonNull android.text.TextPaint ds) {
                    ds.setUnderlineText(true);
                }
            }, ranges.get(i)[0], ranges.get(i)[1], android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    void setTypography(@Nullable Typeface typeface, float fontSizeSp) {
        this.proseTypeface = typeface;
        this.fontSizeSp = Math.max(11f, Math.min(28f, fontSizeSp));
        notifyDataSetChanged();
    }

    /** The accent of the working row's button; null: the theme's. */
    void setAccentColor(@Nullable Integer color) {
        if (java.util.Objects.equals(customAccentColor, color)) return;
        customAccentColor = color;
        if (workingRow != null) bindRun(workingRow);
    }

    void setUserBubbleColors(@Nullable Integer bubbleColor, @Nullable Integer textColor) {
        this.customUserBubbleColor = bubbleColor;
        this.customUserTextColor = textColor;
        notifyDataSetChanged();
    }

    private static boolean isRemoteFileLink(@Nullable String link) {
        if (link == null || link.isEmpty()) return false;
        String lower = link.toLowerCase();
        if (lower.startsWith("file://")) return true;
        if (lower.startsWith("http://") || lower.startsWith("https://")
            || lower.startsWith("mailto:") || lower.startsWith("tel:")) {
            return false;
        }
        return link.contains("/") || link.contains(".");
    }

    /** Every image of the item has a chip in its text. */
    private static boolean allInline(@NonNull ChatModels.Item item) {
        if (item.images.isEmpty() || item.chips.isEmpty()) return false;
        Map<String, String> inline = ChatModels.ImageChip.imagesByMarker(item.chips);
        for (ChatModels.ImageRef img : item.images) {
            boolean shown = false;
            for (Map.Entry<String, String> e : inline.entrySet()) {
                if (e.getValue().equals(img.id) && item.text.contains(e.getKey())) {
                    shown = true;
                    break;
                }
            }
            if (!shown) return false;
        }
        return true;
    }

    private void openImage(String imageId) {
        int idx = indexOfImage(imageId);
        if (idx < 0) {
            imageClickListener.onImageClick(java.util.Collections.singletonList("/v1/images/" + imageId), 0);
        } else {
            imageClickListener.onImageClick(collectAllImageUrls(), idx);
        }
    }

    private int indexOfImage(String imageId) {
        int i = 0;
        for (ChatModels.Item item : rawItems) {
            for (ChatModels.ImageRef img : item.images) {
                if (img.id.equals(imageId)) return i;
                i++;
            }
        }
        return -1;
    }

    @Nullable
    private Bitmap localImage(@NonNull String url) {
        String rest = url.substring(LOCAL_IMAGE.length());
        int colon = rest.lastIndexOf(':');
        if (colon < 0) return null;
        List<Bitmap> list = localImages.get(rest.substring(0, colon));
        try {
            int index = Integer.parseInt(rest.substring(colon + 1));
            return list != null && index < list.size() ? list.get(index) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private List<String> collectAllImageUrls() {
        List<String> urls = new ArrayList<>();
        for (ChatModels.Item item : rawItems) {
            for (ChatModels.ImageRef img : item.images) {
                if (img.url.startsWith(LOCAL_IMAGE)) continue;
                urls.add(img.url);
            }
        }
        return urls;
    }

    @androidx.annotation.VisibleForTesting
    boolean chipThumbKnown(@NonNull String imageId) {
        return chips.knows(imageId);
    }

    void setChipThumbs(@Nullable ChatChips.Thumbs thumbs) {
        this.chipThumbs = thumbs;
    }

    void setClient(@Nullable ChatClient client) {
        this.client = client;
    }

    void submitList(@NonNull List<ChatModels.Item> next) {
        submitList(next, 0);
    }

    /** Older messages in front of the ones shown; the prompts not recorded yet are not among them. */
    void prepend(@NonNull List<ChatModels.Item> older) {
        if (older.isEmpty()) return;
        rawItems.addAll(0, older);
        rebuildRows();
        notifyDataSetChanged();
    }

    /** {@code from}: a prompt sent from here is looked for from this item on, an old one may read the same. */
    void submitList(@NonNull List<ChatModels.Item> next, int from) {
        rawItems.clear();
        rawItems.addAll(next);
        // Prompts sent from here that the list does not have yet stay, with their own images: a reload, a
        // reconnect or switching back must not drop them until the agent's record arrives
        boolean[] used = new boolean[next.size()];
        for (ChatModels.Item mine : new ArrayList<>(pending)) {
            int match = -1;
            // Not by one from before it was sent, which may read the same
            int first = Math.max(from, indexAfter(next, sentAfter.get(mine.id)));
            for (int i = next.size() - 1; i >= first; i--) {
                ChatModels.Item item = next.get(i);
                if (used[i] || (item.kind != ChatModels.Kind.USER && item.kind != ChatModels.Kind.SHELL)) continue;
                if (isOlder(item, mine)) continue;
                if (confirms(mine, item)) {
                    match = i;
                    break;
                }
            }
            if (match >= 0) {
                used[match] = true;
                adoptImages(mine, next.get(match));
                pending.remove(mine);
                recorded(mine.id);
            } else {
                rawItems.add(mine);
            }
        }
        rebuildRows();
        notifyDataSetChanged();
        refreshWorking();
    }

    void addOptimisticUser(@NonNull String text) {
        addOptimisticUser(text, java.util.Collections.emptyList());
    }

    /**
     * A sent prompt shown right away, with its images from the phone's own copies: no round trip to the host
     * before they appear. When the agent's record arrives, those bitmaps also become its images' thumbnails.
     */
    @Nullable
    String addOptimisticUser(@NonNull String text, @NonNull List<Bitmap> images) {
        return addOptimistic(text, images, java.util.Collections.emptyList(), 0);
    }

    /** {@code files}: the names of those without a picture. */
    @Nullable
    String addOptimisticUser(@NonNull String text, @NonNull List<Bitmap> images, @NonNull List<String> files) {
        return addOptimistic(text, images, files, 0);
    }

    /** A prompt written at {@code writtenAtMs}, before this conversation was loaded: older items are not it. */
    @Nullable
    String restoreOptimistic(@NonNull String text, @NonNull List<Bitmap> images, @NonNull List<String> files,
                             long writtenAtMs) {
        return addOptimistic(text, images, files, writtenAtMs);
    }

    @Nullable
    private String addOptimistic(@NonNull String text, @NonNull List<Bitmap> images, @NonNull List<String> files,
                                 long writtenAtMs) {
        String trimmed = text.trim();
        if (trimmed.isEmpty() && images.isEmpty() && files.isEmpty()) return null;
        String id = "optimistic-" + System.nanoTime();
        List<ChatModels.ImageRef> refs = new ArrayList<>();
        for (int i = 0; i < images.size(); i++) {
            refs.add(new ChatModels.ImageRef(id + ":" + i, LOCAL_IMAGE + id + ":" + i, "image/*", null));
        }
        if (!images.isEmpty()) localImages.put(id, new ArrayList<>(images));
        if (!files.isEmpty()) localFiles.put(id, new ArrayList<>(files));
        ChatModels.Item item = new ChatModels.Item(
            id,
            ChatModels.Kind.USER,
            null,
            trimmed,
            null,
            null,
            null,
            null,
            null,
            refs
        );
        if (writtenAtMs > 0) writtenAt.put(id, writtenAtMs); else noteLast(id);
        rawItems.add(item);
        pending.add(item);
        rows.add(DisplayRow.single(item));
        notifyItemInserted(rows.size() - 1);
        return id;
    }

    private void noteLast(@NonNull String id) {
        for (int i = rawItems.size() - 1; i >= 0; i--) {
            if (rawItems.get(i).id.startsWith("optimistic-")) continue;
            sentAfter.put(id, rawItems.get(i).id);
            return;
        }
    }

    private static int indexAfter(@NonNull List<ChatModels.Item> items, @Nullable String id) {
        if (id == null) return 0;
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i).id.equals(id)) return i + 1;
        }
        return 0;
    }

    private void forget(@NonNull String id) {
        failures.remove(id);
        localFiles.remove(id);
        inQueue.remove(id);
        sentAfter.remove(id);
        writtenAt.remove(id);
    }

    /** When a bubble that was restored was written; the agent's clock may be a little off. */
    private final java.util.Map<String, Long> writtenAt = new java.util.HashMap<>();
    private static final long CLOCKS_DIFFER_MS = 60_000L;
    @Nullable private java.util.function.Consumer<String> recordedListener;

    /** Hears the id of each bubble whose prompt the agent has recorded. */
    void setRecordedListener(@Nullable java.util.function.Consumer<String> listener) {
        recordedListener = listener;
    }

    private void recorded(@NonNull String id) {
        forget(id);
        if (recordedListener != null) recordedListener.accept(id);
    }

    /** Whether the bubble {@code id} is in the conversation shown. */
    boolean holds(@NonNull String id) {
        return hasItem(id);
    }

    /** Whether the bubble {@code item} waits in the agent's queue, as far as the daemon tells. */
    private boolean isWaiting(@NonNull ChatModels.Item item) {
        if (!item.id.startsWith("optimistic-")) return false;
        if (!queueKnown) return queued;
        Long goes = inQueue.get(item.id);
        return goes != null && goes == 0;
    }

    /** Hears of "Edit" under a queued prompt. */
    interface TakeBackListener {
        /** {@code queueId}: that one, null for all. {@code waiting}: their bubbles, oldest first. */
        void onTakeBack(@Nullable String queueId, @NonNull List<ChatModels.Item> waiting);
    }

    void setTakeBackListener(@Nullable TakeBackListener listener) {
        takeBackListener = listener;
    }

    /** What of the queue can be taken back, for the {@link #setQueue} of the same state frame. */
    void setTakeBack(@Nullable ChatTakeBack takeBack) {
        this.takeBack = takeBack;
    }

    /** While an answer is awaited the buttons do nothing. */
    void setTaking(boolean taking) {
        if (this.taking == taking) return;
        this.taking = taking;
        for (String id : takeIds.keySet()) notifyRow(id);
        if (takeAllOn != null) notifyRow(takeAllOn);
    }

    /** Whether the bubble stands for a prompt that was not sent from here, as far as the app knows. */
    static boolean isFromQueue(@NonNull String bubbleId) {
        return bubbleId.startsWith(FROM_QUEUE);
    }

    /** These prompts are out of the queue and in the composer. The daemon may name them once more before it knows. */
    void takenBack(@NonNull List<String> bubbleIds) {
        for (String id : bubbleIds) {
            for (ChatModels.Item mine : new ArrayList<>(pending)) {
                Long goes = inQueue.get(id);
                if (mine.id.equals(id) && goes != null && goes == 0) {
                    takenEarly.add(new android.util.Pair<>(android.os.SystemClock.uptimeMillis(), mine));
                }
            }
            removeOptimistic(id);
            // Another conversation is shown by now
            for (List<ChatModels.Item> others : pendingBySession.values()) others.removeIf(i -> i.id.equals(id));
            localImages.remove(id);
            forget(id);
        }
    }

    /** Notes which bubbles can be taken back. {@code bubbles} are in the order of the queue. Whether that changed. */
    private boolean noteTakeBack(@NonNull ChatModels.Item[] bubbles) {
        Map<String, String> ids = new java.util.HashMap<>();
        String last = null;
        int count = 0;
        for (int i = 0; takeBack != null && i < bubbles.length; i++) {
            if (bubbles[i] == null) continue;
            if (takeBack.all) {
                last = bubbles[i].id;
                count++;
            } else if (takeBack.idAt(i) != null) {
                ids.put(bubbles[i].id, takeBack.idAt(i));
            }
        }
        boolean changed = !ids.equals(takeIds) || !java.util.Objects.equals(last, takeAllOn) || count != takeAllCount;
        takeIds = ids;
        takeAllOn = last;
        takeAllCount = count;
        return changed;
    }

    /** "Edit" under the queued prompt {@code item}, null when it cannot be taken back. */
    @Nullable
    private TextView takeBackButton(@NonNull ChatModels.Item item) {
        String id = takeIds.get(item.id);
        boolean all = id == null && item.id.equals(takeAllOn);
        if (takeBackListener == null || (id == null && !all)) return null;
        boolean several = all && takeAllCount > 1;
        TextView edit = lineButton(several ? "Edit all" : "Edit", R.drawable.ui_ic_edit);
        edit.setContentDescription(several ? "Take all " + takeAllCount + " back into the composer, as one"
            : "Take it back into the composer");
        edit.setEnabled(!taking);
        edit.setAlpha(taking ? 0.45f : 1f);
        edit.setOnClickListener(v -> {
            List<ChatModels.Item> waiting = new ArrayList<>();
            if (all) {
                for (ChatModels.Item mine : pending) if (isWaiting(mine)) waiting.add(mine);
            } else {
                waiting.add(item);
            }
            takeBackListener.onTakeBack(id, waiting);
        });
        return edit;
    }

    /** Whether {@code item} stays behind what arrives: it waits, or was just taken up. */
    private boolean staysLast(@NonNull ChatModels.Item item) {
        SendFailure failure = failures.get(item.id);
        if (failure != null && !failure.unsure) return false;
        return queueKnown ? inQueue.containsKey(item.id) : isWaiting(item);
    }

    /** Puts the queued prompts behind everything else. Whether that moved anything. */
    private boolean settleQueued() {
        List<ChatModels.Item> last = new ArrayList<>();
        for (ChatModels.Item mine : pending) {
            if (staysLast(mine)) last.add(mine);
        }
        int start = rawItems.size() - last.size();
        boolean settled = start >= 0;
        for (int i = 0; settled && i < last.size(); i++) settled = rawItems.get(start + i) == last.get(i);
        if (settled) return false;
        rawItems.removeAll(last);
        rawItems.addAll(last);
        return true;
    }

    /**
     * The prompts the agent holds in its queue, oldest first: each gets the bubble it was sent with, or one of
     * its own. Null although it {@code holds} some: an older daemon, or an agent that does not tell (agy).
     * Whether the list changed.
     */
    boolean setQueue(@Nullable List<String> queue, boolean holds) {
        if (queue == null && holds) {
            queueKnown = false;
            return noteTakeBack(new ChatModels.Item[0]);
        }
        // Their marks were by the other rule
        boolean changed = !queueKnown && queued;
        queueKnown = true;
        List<String> texts = queue != null ? queue : java.util.Collections.emptyList();
        List<ChatModels.Item> free = new ArrayList<>();
        for (ChatModels.Item mine : pending) {
            SendFailure failure = failures.get(mine.id);
            if (failure == null || failure.unsure) free.add(mine);
        }
        ChatModels.Item[] bubbles = new ChatModels.Item[texts.size()];
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < bubbles.length; i++) {
                for (int k = 0; bubbles[i] == null && k < free.size(); k++) {
                    if (ChatSendTracking.isQueued(free.get(k).text, texts.get(i), pass == 0)) bubbles[i] = free.remove(k);
                }
            }
        }
        long now = android.os.SystemClock.uptimeMillis();
        List<android.util.Pair<Long, ChatModels.Item>> late = new ArrayList<>(takenEarly);
        // Those that no news of the queue names any more are through
        takenEarly.clear();
        for (int i = 0; i < bubbles.length; i++) {
            if (bubbles[i] == null) {
                android.util.Pair<Long, ChatModels.Item> taken = null;
                for (android.util.Pair<Long, ChatModels.Item> t : late) {
                    if (now - t.first < QUEUE_GRACE_MS && ChatSendTracking.isQueued(t.second.text, texts.get(i), false)) {
                        taken = t;
                        break;
                    }
                }
                if (taken != null) {
                    late.remove(taken);
                    takenEarly.add(taken);
                    continue;
                }
                String id = FROM_QUEUE + System.nanoTime() + "-" + i;
                bubbles[i] = new ChatModels.Item(id, ChatModels.Kind.USER, null, texts.get(i).trim(), null, null,
                    null, null, null, new ArrayList<>());
                noteLast(id);
                rawItems.add(bubbles[i]);
            }
            Long before = inQueue.put(bubbles[i].id, 0L);
            // It arrived after all
            changed |= failures.remove(bubbles[i].id) != null || before == null || before != 0;
        }
        for (ChatModels.Item gone : free) {
            Long goes = inQueue.get(gone.id);
            if (goes == null || goes != 0) continue;
            changed = true;
            if (gone.id.startsWith(FROM_QUEUE) && hasArrived(gone, now)) {
                pending.remove(gone);
                rawItems.remove(gone);
                forget(gone.id);
                continue;
            }
            inQueue.put(gone.id, now + QUEUE_GRACE_MS);
            queueHandler.postDelayed(() -> dropUnrecorded(gone), QUEUE_GRACE_MS);
        }
        List<ChatModels.Item> waiting = new ArrayList<>();
        for (ChatModels.Item bubble : bubbles) if (bubble != null) waiting.add(bubble);
        pending.removeAll(waiting);
        pending.addAll(waiting);
        changed |= settleQueued();
        changed |= noteTakeBack(bubbles);
        if (changed) {
            rebuildRows();
            notifyDataSetChanged();
            refreshWorking();
        }
        return changed;
    }

    private boolean hasArrived(@NonNull ChatModels.Item mine, long now) {
        for (android.util.Pair<Long, ChatModels.Item> a : arrived) {
            if (now - a.first < 15_000L && confirms(mine, a.second)) return true;
        }
        return false;
    }

    /** A command such as /compact is never recorded, and a prompt can be taken back out of the queue. */
    private void dropUnrecorded(@NonNull ChatModels.Item mine) {
        Long goes = inQueue.get(mine.id);
        if (goes == null || goes == 0 || android.os.SystemClock.uptimeMillis() < goes) return;
        removeOptimistic(mine.id);
        // Of a conversation that is not shown
        for (List<ChatModels.Item> others : pendingBySession.values()) others.remove(mine);
        localImages.remove(mine.id);
        forget(mine.id);
    }

    /**
     * Sharper copies of the images of the prompt {@code id}: the bubble shows the composer's small previews at
     * once, these replace them when decoded. If the agent's record already took the bubble's place, they become
     * its thumbnails.
     */
    void upgradeOwnImages(@NonNull String id, @NonNull List<Bitmap> images) {
        List<Bitmap> mine = localImages.get(id);
        if (mine != null) {
            for (int k = 0; k < Math.min(mine.size(), images.size()); k++) {
                if (images.get(k) != null) mine.set(k, images.get(k));
            }
        } else {
            List<String> urls = adoptedUrls.remove(id);
            if (urls == null || client == null) return;
            for (int k = 0; k < Math.min(urls.size(), images.size()); k++) {
                if (images.get(k) != null) client.seedBitmap(urls.get(k), THUMB_WIDTH, images.get(k));
            }
        }
        notifyDataSetChanged();
    }

    /** Whether {@code item} was there before the restored prompt {@code mine} was written. */
    private boolean isOlder(@NonNull ChatModels.Item item, @NonNull ChatModels.Item mine) {
        Long written = writtenAt.get(mine.id);
        if (written == null) return false;
        long at = ChatWorkingIndicator.parseTimestamp(item.timestamp);
        return at > 0 && at < written - CLOCKS_DIFFER_MS;
    }

    /** Whether the agent's record {@code item} is the prompt {@code mine} sent from here. */
    private static boolean confirms(@NonNull ChatModels.Item mine, @NonNull ChatModels.Item item) {
        String trimmed = item.kind == ChatModels.Kind.SHELL ? "!" + item.text.trim() : item.text.trim();
        String existingText = mine.text.trim();
        if (item.kind == ChatModels.Kind.SHELL) existingText = "!" + existingText.replaceFirst("^!\\s*", "");
        return ChatSendTracking.sameText(existingText, trimmed)
            || (existingText.isEmpty() && !item.images.isEmpty());
    }

    /** The phone's own copies of {@code mine}'s images become the thumbnails of the agent's record. */
    private void adoptImages(@NonNull ChatModels.Item mine, @NonNull ChatModels.Item item) {
        List<Bitmap> own = localImages.remove(mine.id);
        if (own == null) return;
        ChatClient c = client;
        List<String> urls = new ArrayList<>();
        for (int k = 0; k < Math.min(own.size(), item.images.size()); k++) {
            // "[Image #1] text": the image is drawn as a chip, which keeps its own small thumbnails by id
            chips.seed(item.images.get(k).id, own.get(k));
            if (c == null) continue;
            c.seedBitmap(item.images.get(k).url, THUMB_WIDTH, own.get(k));
            urls.add(item.images.get(k).url);
        }
        if (c != null) adoptedUrls.put(mine.id, urls);
    }

    /** Remove the most recent optimistic local user bubble (used when send fails). */
    void removeLastOptimistic(@Nullable String text) {
        String target = text != null ? text.trim() : null;
        for (int i = rawItems.size() - 1; i >= 0; i--) {
            ChatModels.Item item = rawItems.get(i);
            if (!item.id.startsWith("optimistic-") || item.id.startsWith(FROM_QUEUE)) continue;
            if (target == null || target.isEmpty() || item.text.trim().equals(target)) {
                rawItems.remove(i);
                pending.remove(item);
                localImages.remove(item.id);
                forget(item.id);
                rebuildRows();
                notifyDataSetChanged();
                refreshWorking();
                return;
            }
        }
    }

    void upsert(@NonNull ChatModels.Item item) {
        upsertRow(item);
        refreshWorking();
    }

    private void upsertRow(@NonNull ChatModels.Item item) {
        // 1. Reconcile matching optimistic local user message in-place (zero duplicate bubble!).
        if ((item.kind == ChatModels.Kind.USER || item.kind == ChatModels.Kind.SHELL) && !hasItem(item.id)) {
            arrived.addLast(new android.util.Pair<>(android.os.SystemClock.uptimeMillis(), item));
            if (arrived.size() > 5) arrived.removeFirst();
            // A `!` prompt sent from here comes back as a shell item
            String trimmed = item.kind == ChatModels.Kind.SHELL
                ? "!" + item.text.trim() : item.text.trim();
            // No floor: a prompt sent while the agent works is queued, and many tool items can land after its
            // bubble before the agent records it. Oldest first: a burst of prompts comes back in the order sent.
            for (int i = 0; i < rawItems.size(); i++) {
                ChatModels.Item existing = rawItems.get(i);
                if (!existing.id.startsWith("optimistic-")) continue;
                if (confirms(existing, item)) {
                    adoptImages(existing, item);
                    pending.remove(existing);
                    Long goes = inQueue.get(existing.id);
                    if (goes != null && goes == 0)
                        takenEarly.add(new android.util.Pair<>(android.os.SystemClock.uptimeMillis(), existing));
                    // It arrived after all
                    recorded(existing.id);
                    rawItems.set(i, item);
                    // The agent may take a later one first
                    settleQueued();
                    int oldRowCount = rows.size();
                    rebuildRows();
                    if (rows.size() == oldRowCount && !rows.isEmpty()) {
                        for (int r = rows.size() - 1; r >= 0; r--) {
                            if (item.id.equals(rows.get(r).id)) {
                                notifyItemChanged(r);
                                return;
                            }
                        }
                    }
                    notifyDataSetChanged();
                    return;
                }
            }
        }

        // 2. Update existing item by id.
        for (int i = rawItems.size() - 1; i >= 0; i--) {
            if (rawItems.get(i).id.equals(item.id)) {
                rawItems.set(i, item);
                int oldRowCount = rows.size();
                rebuildRows();
                if (rows.size() == oldRowCount && !rows.isEmpty()) {
                    // The row holding the item: a single row by id, else
                    // the activity group (tool calls) it sits in
                    int pos = positionOf(item.id);
                    notifyItemChanged(pos >= 0 ? pos : rows.size() - 1);
                } else {
                    notifyDataSetChanged();
                }
                return;
            }
        }

        // 3. Fast-path append at tail (avoids rebinding the entire RecyclerView!).
        int prevRowCount = rows.size();
        // Queued prompts stay last: what the agent does meanwhile goes in front of them
        int waiting = 0;
        while (waiting < rawItems.size() && staysLast(rawItems.get(rawItems.size() - 1 - waiting))) waiting++;
        rawItems.add(rawItems.size() - waiting, item);
        int at = rows.size() - waiting;
        for (int i = 0; i < waiting; i++) {
            if (at < 0 || rows.get(at + i).single != rawItems.get(rawItems.size() - waiting + i)) {
                // An answer line sits between them
                rebuildRows();
                notifyDataSetChanged();
                return;
            }
        }
        if (!isActivityKind(item.kind)) {
            rows.add(at, DisplayRow.single(item));
            notifyItemInserted(at);
        } else if (at > 0 && rows.get(at - 1).activity != null) {
            rows.get(at - 1).activity.add(item);
            notifyItemChanged(at - 1);
        } else {
            List<ChatModels.Item> run = new ArrayList<>();
            run.add(item);
            rows.add(at, DisplayRow.activity(run));
            notifyItemInserted(at);
        }
        if (prevRowCount > rows.size()) {
            notifyDataSetChanged();
        }
    }

    private boolean hasItem(@NonNull String id) {
        for (int i = rawItems.size() - 1; i >= 0; i--) {
            if (rawItems.get(i).id.equals(id)) return true;
        }
        return false;
    }

    /** The id of the row at {@code position}; null for the card and the working row. */
    @Nullable
    String rowId(int position) {
        return position >= 0 && position < rows.size() ? rows.get(position).id : null;
    }

    int positionOfRow(@NonNull String rowId) {
        for (int i = rows.size() - 1; i >= 0; i--) {
            if (rows.get(i).id.equals(rowId)) return i;
        }
        return -1;
    }

    @Nullable
    String lastRowId() {
        return rowId(rows.size() - 1);
    }

    /**
     * The first row of the answer the conversation ends with: the agent's messages with nothing in between, those
     * after {@code read} only. Null when it does not end with one.
     */
    @Nullable
    String answerStart(@Nullable String read) {
        String start = null;
        for (int i = rows.size() - 1; i >= 0; i--) {
            DisplayRow row = rows.get(i);
            if (row.single == null || row.single.kind != ChatModels.Kind.ASSISTANT || row.id.equals(read)) break;
            start = row.id;
        }
        return start;
    }

    /** The position of the last message you sent, or -1 when there is none. */
    int lastUserPosition() {
        for (int i = rows.size() - 1; i >= 0; i--) {
            ChatModels.Item item = rows.get(i).single;
            if (item != null && (item.kind == ChatModels.Kind.USER
                || item.kind == ChatModels.Kind.SHELL)) return i;
        }
        return -1;
    }

    /** The positions of all the messages you sent, ascending. */
    @NonNull
    int[] userPositions() {
        int n = 0;
        int[] out = new int[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            ChatModels.Item item = rows.get(i).single;
            if (item != null && (item.kind == ChatModels.Kind.USER || item.kind == ChatModels.Kind.SHELL)) out[n++] = i;
        }
        return java.util.Arrays.copyOf(out, n);
    }

    /** How many messages the conversation has (not the working row or the card): what "new items" counts. */
    int messageCount() {
        return rawItems.size();
    }

    private void rebuildRows() {
        rows.clear();
        List<ChatModels.Item> run = null;
        Set<String> placed = new HashSet<>();
        for (Summary s : summaries) {
            if (s.afterItemId == null) {
                rows.add(DisplayRow.summary(s.id, s.text));
                placed.add(s.id);
            }
        }
        for (ChatModels.Item item : rawItems) {
            if (isActivityKind(item.kind)) {
                // Some agents record that they thought, but not what
                if (item.kind != ChatModels.Kind.THINKING || !item.text.trim().isEmpty()) {
                    if (run == null) run = new ArrayList<>();
                    run.add(item);
                }
            } else {
                if (run != null) {
                    rows.add(DisplayRow.activity(run));
                    run = null;
                }
                rows.add(DisplayRow.single(item));
            }
            for (Summary s : summaries) {
                if (item.id.equals(s.afterItemId) && placed.add(s.id)) {
                    if (run != null) {
                        rows.add(DisplayRow.activity(run));
                        run = null;
                    }
                    rows.add(DisplayRow.summary(s.id, s.text));
                }
            }
        }
        if (run != null) {
            rows.add(DisplayRow.activity(run));
        }
        // An anchor that is gone (the list was replaced): the line goes to the end
        for (Summary s : summaries) {
            if (placed.add(s.id)) rows.add(DisplayRow.summary(s.id, s.text));
        }
    }

    private static boolean isActivityKind(ChatModels.Kind kind) {
        return kind == ChatModels.Kind.TOOL_CALL
            || kind == ChatModels.Kind.THINKING
            || kind == ChatModels.Kind.DIFF;
    }

    @Override
    public int getItemCount() {
        return rows.size() + (card != null ? 1 : 0) + (workingShown ? 1 : 0);
    }

    @Override
    public int getItemViewType(int position) {
        if (position < rows.size()) return TYPE_ROW;
        return card != null && position == rows.size() ? TYPE_CARD : TYPE_WORKING;
    }

    /** Where the "working" row sits: after the rows and the card. */
    private int workingPosition() {
        return rows.size() + (card != null ? 1 : 0);
    }

    void setQuestionCardListener(@Nullable ChatQuestionCard.Listener listener) {
        this.cardListener = listener;
    }

    /**
     * Shows the question or approval as the last row, or removes it (null). A dialog with the signature of the one
     * shown changes nothing, so the card is not rebound while the state frames repeat. Returns whether the list
     * changed.
     */
    boolean setQuestionCard(@Nullable ChatQuestionModel next) {
        if (card == null && next == null) return false;
        if (card != null && next != null && card.signature.equals(next.signature)) return false;
        boolean had = card != null;
        card = next;
        if (!had) {
            notifyItemInserted(rows.size());
        } else if (next == null) {
            notifyItemRemoved(rows.size());
        } else {
            notifyItemChanged(rows.size());
        }
        return true;
    }

    /** Draws the card again from its model (a free-text answer was taken); the selection is the model's. */
    void refreshQuestionCard() {
        if (card != null) notifyItemChanged(rows.size());
    }

    /** The dialog shown now, or null. */
    @Nullable
    ChatQuestionModel questionCard() {
        return card;
    }

    /** Leaves a one-line summary of an answer after the last message. */
    void addSummary(@NonNull String text) {
        String after = rawItems.isEmpty() ? null : rawItems.get(rawItems.size() - 1).id;
        Summary summary = new Summary("sum:" + (summarySeq++), after, text);
        summaries.add(summary);
        rows.add(DisplayRow.summary(summary.id, summary.text));
        notifyItemInserted(rows.size() - 1);
    }

    void removeLastSummary() {
        if (summaries.isEmpty()) return;
        summaries.remove(summaries.size() - 1);
        rebuildRows();
        notifyDataSetChanged();
    }

    /** Shows the answer lines of {@code sessionId}; the current conversation's lines are kept for later. */
    void useSummariesOf(@NonNull String sessionId) {
        List<ChatModels.Item> nextPending = pendingBySession.get(sessionId);
        if (nextPending == null) {
            nextPending = new ArrayList<>();
            pendingBySession.put(sessionId, nextPending);
        }
        if (pending != nextPending) {
            // Until its first state frame
            queueKnown = false;
            queued = false;
            takenEarly.clear();
            takeBack = null;
            noteTakeBack(new ChatModels.Item[0]);
        }
        pending = nextPending;
        List<Summary> next = summariesBySession.get(sessionId);
        if (next == null) {
            next = new ArrayList<>();
            summariesBySession.put(sessionId, next);
        }
        if (next == summaries) return;
        boolean changed = !summaries.isEmpty() || !next.isEmpty();
        summaries = next;
        if (changed) {
            rebuildRows();
            notifyDataSetChanged();
        }
    }

    void clearSummaries() {
        if (summaries.isEmpty()) return;
        summaries.clear();
        rebuildRows();
        notifyDataSetChanged();
    }

    /**
     * The state of the agent: a working one gets a row with animated dots at the end of the list, one that
     * waits for you (dialog) or idles does not.
     */
    void setAgentState(@Nullable String state, boolean dialogOpen) {
        setAgentState(state, dialogOpen, 0);
    }

    /** {@code stateSinceMs}: when the daemon says the state began (0 if it does not). */
    void setAgentState(@Nullable String state, boolean dialogOpen, long stateSinceMs) {
        if ("working".equals(state)) {
            // The moment the app saw it work; a later turn or conversation starts again
            if (!"working".equals(agentState) || workingSeenAtMs == 0) workingSeenAtMs = System.currentTimeMillis();
        } else {
            workingSeenAtMs = 0;
        }
        agentState = state;
        agentDialogOpen = dialogOpen;
        agentStateSinceMs = stateSinceMs;
        refreshWorking();
    }

    /** The daemon says the agent compacts the conversation: the working row reads so, counting from now. */
    void setCompacting(boolean compacting) {
        setCompacting(compacting, System.currentTimeMillis());
    }

    void setCompacting(boolean compacting, long sinceMs) {
        if (compacting == (compactingSinceMs != 0)) return;
        compactingSinceMs = compacting ? sinceMs : 0;
        refreshWorking();
    }

    /** What the working row's command and "Background" button do. */
    void setRunListener(@Nullable ChatWorkingIndicator.RunListener listener) {
        this.runListener = listener;
    }

    /** The daemon says whether the foreground command can move to the background (the working row's button). */
    void setCanBackground(boolean can) {
        if (canBackground == can) return;
        canBackground = can;
        if (workingRow != null) bindRun(workingRow);
        else if (workingShown) notifyItemChanged(workingPosition());
    }

    /** True while the working row is in the list. */
    private boolean workingShown;

    /** Adds, removes or (with {@code rebind}) redraws the working row to match {@link #working}. */
    private void syncWorkingRow(boolean rebind) {
        boolean next = working != null;
        boolean prev = workingShown;
        if (prev == next) {
            if (!next) return;
            if (!rebind) return;
            if (workingRow != null) workingRow.bind(working);
            else notifyItemChanged(workingPosition());
            return;
        }
        workingShown = next;
        if (next) {
            notifyItemInserted(workingPosition());
        } else {
            workingRow = null;
            notifyItemRemoved(workingPosition());
        }
    }

    boolean canBackground() {
        return canBackground;
    }

    /** What the agent works on now (the working row's model), or null while it does not work. */
    @Nullable
    ChatWorkingIndicator.Model workingModel() {
        return working;
    }

    /** The agent's queue size (the daemon's {@code queueSize}); shown next to the working row. */
    private int queueSize;

    /** The daemon says how many prompts wait in the agent's queue. Only the working row's note changes. */
    void setQueueSize(int size) {
        size = Math.max(0, size);
        if (queueSize == size) return;
        queueSize = size;
        if (workingRow != null) workingRow.setQueueSize(size);
    }

    /** True while the "working" row is the last row of the list. */
    boolean showsWorkingRow() {
        return workingShown;
    }

    private void refreshWorking() {
        ChatWorkingIndicator.Model next = ChatWorkingIndicator.compute(
            agentState, agentDialogOpen, rawItems, agentStateSinceMs, workingSeenAtMs, compactingSinceMs);
        syncAnswerActions();
        ChatWorkingIndicator.Model prev = working;
        if (java.util.Objects.equals(prev, next)) return;
        working = next;
        syncWorkingRow(true);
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
        LinearLayout root = holder.container;
        root.removeAllViews();
        root.setOnLongClickListener(null);
        root.setLongClickable(false);
        if (position >= rows.size()) {
            if (card != null && position == rows.size()) {
                bindCard(root, card);
            } else {
                bindWorking(root);
            }
            return;
        }
        DisplayRow row = rows.get(position);
        if (row.summary != null) {
            bindSummary(root, row.summary);
            return;
        }

        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int accent = customUserBubbleColor != null
            ? customUserBubbleColor
            : MaterialColors.getColor(root, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);
        int onAccent;
        if (customUserTextColor != null) {
            onAccent = customUserTextColor;
        } else if (customUserBubbleColor != null) {
            onAccent = ColorUtils.calculateLuminance(accent) < 0.45 ? Color.WHITE : 0xFF141218;
        } else {
            onAccent = MaterialColors.getColor(root, dev.pschmitt.termux.shared.R.attr.termuxUiOnPrimary);
        }

        if (row.single != null) {
            root.setPadding(dp(18), dp(6), dp(18), dp(6));
            if (row.single.kind == ChatModels.Kind.USER) {
                bindUser(root, row.single, accent, onAccent);
            } else if (row.single.kind == ChatModels.Kind.SHELL) {
                bindShell(root, row.single, accent, fg, muted);
            } else if (row.single.kind == ChatModels.Kind.SYSTEM) {
                bindSystem(root, row.single, muted);
            } else {
                bindAssistant(root, row.single, fg, muted, shelf, showsActions(position));
            }
        } else if (row.activity != null) {
            root.setPadding(dp(18), dp(2), dp(18), dp(2));
            bindActivityGroup(root, row.id, row.activity, fg, muted, shelf, position);
        }
    }

    private void bindCard(LinearLayout root, @NonNull ChatQuestionModel model) {
        root.setGravity(Gravity.START);
        root.setPadding(dp(14), dp(6), dp(14), dp(6));
        ChatQuestionCard view = newQuestionCard(root);
        view.bind(model);
        root.addView(view, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** An empty card in the colours and font size of the conversation. */
    @NonNull
    ChatQuestionCard newQuestionCard(@NonNull View root) {
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int accent = customUserBubbleColor != null
            ? customUserBubbleColor
            : MaterialColors.getColor(root, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);
        int onAccent;
        if (customUserTextColor != null) {
            onAccent = customUserTextColor;
        } else if (customUserBubbleColor != null) {
            onAccent = ColorUtils.calculateLuminance(accent) < 0.45 ? Color.WHITE : 0xFF141218;
        } else {
            onAccent = MaterialColors.getColor(root, dev.pschmitt.termux.shared.R.attr.termuxUiOnPrimary);
        }
        return new ChatQuestionCard(context, fontSizeSp / 16f, shelf, accent, onAccent, fg, muted,
            new ChatQuestionCard.Listener() {
                @Override
                public void onOption(@NonNull String key, @NonNull String summary) {
                    if (cardListener != null) cardListener.onOption(key, summary);
                }

                @Override
                public void onOptions(@NonNull List<String> keys, @NonNull String summary) {
                    if (cardListener != null) cardListener.onOptions(keys, summary);
                }

                @Override
                public void onEscape() {
                    if (cardListener != null) cardListener.onEscape();
                }

                @Override
                public void onAnswers(@NonNull org.json.JSONArray answers, @NonNull String summary) {
                    if (cardListener != null) cardListener.onAnswers(answers, summary);
                }

                @Override
                public void onOther(int question) {
                    if (cardListener != null) cardListener.onOther(question);
                }
            });
    }

    private void bindSummary(LinearLayout root, @NonNull String text) {
        root.setGravity(Gravity.START);
        root.setPadding(dp(18), dp(4), dp(18), dp(4));
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(muted);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, fontSizeSp * 0.875f);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        android.graphics.drawable.Drawable check = ContextCompat.getDrawable(context, R.drawable.ui_ic_check);
        if (check != null) {
            check = check.mutate();
            check.setTint(muted);
            check.setBounds(0, 0, dp(16), dp(16));
            tv.setCompoundDrawablesRelative(check, null, null, null);
            tv.setCompoundDrawablePadding(dp(8));
        }
        root.addView(tv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void bindRun(@NonNull ChatWorkingIndicator.Row row) {
        int accent = customAccentColor != null ? customAccentColor
            : MaterialColors.getColor(row, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary, 0xFF5E81AC);
        row.setRun(canBackground, accent, runListener);
    }

    private void bindWorking(LinearLayout root) {
        root.setGravity(Gravity.START);
        root.setPadding(dp(18), dp(6), dp(18), dp(6));
        if (working == null) return;
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        ChatWorkingIndicator.Row indicator = new ChatWorkingIndicator.Row(context, muted, fontSizeSp);
        indicator.bind(working);
        indicator.setQueueSize(queueSize);
        bindRun(indicator);
        workingRow = indicator;
        root.addView(indicator, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    @Override
    public void onViewRecycled(@NonNull Holder holder) {
        if (workingRow != null && workingRow.getParent() == holder.container) workingRow = null;
    }

    /** The agent holds prompts sent while it works; unconfirmed bubbles say so. */
    private boolean queued;

    void setQueued(boolean queued) {
        if (this.queued == queued) return;
        this.queued = queued;
        // With the texts known, setQueue did it
        if (queueKnown) return;
        if (settleQueued()) {
            rebuildRows();
            notifyDataSetChanged();
            return;
        }
        for (int i = 0; i < rows.size(); i++) {
            ChatModels.Item item = rows.get(i).single;
            if (item != null && item.id.startsWith("optimistic-")) notifyItemChanged(i);
        }
    }

    private void bindUser(LinearLayout root, ChatModels.Item item, int accent, int onAccent) {
        root.setGravity(Gravity.END);
        LinearLayout bubble = new LinearLayout(context);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(dp(14), dp(9), dp(14), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(accent);
        bubble.setBackground(bg);

        // A prompt of images only ("[Image #1]" and nothing else): the pictures, large, and no chip line
        ChatUploadPaths sent = ChatUploadPaths.of(item.text);
        List<String> files = localFiles.get(item.id);
        if (files == null) {
            files = new ArrayList<>(sent.names);
            // Those that are shown below
            if (!item.images.isEmpty()) files.removeIf(ChatUploadPaths::isImage);
        }
        boolean imagesOnly = !item.images.isEmpty()
            && sent.text.replaceAll("\\[Image #\\d+\\]", "").trim().isEmpty();
        // A queued one of images only, sent elsewhere: the pictures come with the agent's record
        String text = item.text.isEmpty() && item.images.isEmpty() && item.id.startsWith(FROM_QUEUE)
            ? "An image" : sent.text;
        for (String file : files) bubble.addView(fileChip(file, onAccent));
        if (!text.trim().isEmpty() && !imagesOnly) {
            TextView tv = new TextView(context);
            tv.setTextColor(onAccent);
            tv.setTextSize(fontSizeSp);
            if (proseTypeface != null) tv.setTypeface(proseTypeface);
            tv.setLineSpacing(0f, 1.3f);
            tv.setTextIsSelectable(true);
            Map<String, String> inline = ChatModels.ImageChip.imagesByMarker(item.chips);
            CharSequence shown = linkifyPrompt(chips.render(text, inline, tv));
            tv.setText(shown);
            if (shown instanceof android.text.Spanned
                && ((android.text.Spanned) shown).getSpans(0, shown.length(), android.text.style.ClickableSpan.class).length > 0) {
                // Long-press selection still works with LinkMovementMethod
                tv.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
            }
            if (!inline.isEmpty()) chips.onTap(tv, this::openImage);
            quoteSelection(tv);
            markSearch(tv, item);
            if (!files.isEmpty()) tv.setPadding(0, dp(8), 0, 0);
            // As wide as it needs: the default would cut it to the width of the files
            bubble.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        // Beside the text, and "Message menu" in the toolbar of what is selected in it
        withMenu(bubble, item, text.trim().isEmpty() || imagesOnly ? null : () -> showSelectable(text));
        // Images shown inline as chips are not shown again below the bubble
        if (imagesOnly) {
            addImageStrip(bubble, item.images, 0, true);
        } else if (!allInline(item)) {
            addImageStrip(bubble, item.images, dp(8));
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(dp(48));
        root.addView(bubble, lp);

        SendFailure failure = failures.get(item.id);
        if (failure != null) {
            root.addView(sendFailureLine(item, failure), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else if (isWaiting(item)) {
            // Sent, but the agent holds it until its turn ends
            int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
            float sp = Math.max(12.5f, fontSizeSp * 0.8f);
            TextView caption = new TextView(context);
            caption.setText("Queued");
            caption.setTextSize(sp);
            caption.setTextColor(muted);
            lineIcon(caption, R.drawable.ui_ic_schedule, muted, sp);
            TextView edit = takeBackButton(item);
            if (edit == null) {
                caption.setPadding(0, dp(4), dp(6), 0);
                root.addView(caption, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                LinearLayout line = new LinearLayout(context);
                line.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
                line.addView(caption);
                LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                elp.setMarginStart(dp(12));
                line.addView(edit, elp);
                root.addView(line, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
    }

    /** Salmon for a prompt the agent refused or never got, amber for one that may still arrive. */
    static final int FAILED_COLOR = 0xFFF4A49A;
    static final int UNSURE_COLOR = 0xFFE9B96E;

    /** A button in the line under a prompt: a small outlined pill, so that it is no more words beside the status. */
    @NonNull
    private TextView lineButton(@NonNull String label, int iconRes) {
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int accent = customAccentColor != null ? customAccentColor
            : MaterialColors.getColor(context, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary, fg);
        float sp = Math.max(12.5f, fontSizeSp * 0.8f);
        TextView button = new TextView(context);
        button.setText(label);
        button.setTextColor(fg);
        button.setTextSize(sp);
        button.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        button.setGravity(Gravity.CENTER_VERTICAL);
        button.setMinHeight(dp(42));
        lineIcon(button, iconRes, accent, sp);
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(20));
        pill.setColor(ColorUtils.blendARGB(surface, fg, 0.08f));
        pill.setStroke(dp(1), ColorUtils.blendARGB(surface, fg, 0.28f));
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(20));
        mask.setColor(0xFF000000);
        // It can be hit a little above and below what is drawn. The padding comes after: an inset brings its own
        button.setBackground(new android.graphics.drawable.InsetDrawable(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(ColorUtils.setAlphaComponent(fg, 50)), pill, mask),
            0, dp(5), 0, dp(5)));
        button.setPadding(dp(11), dp(5), dp(13), dp(5));
        return button;
    }

    /** An icon before the words of a line under a prompt, as high as they are. */
    private void lineIcon(@NonNull TextView view, int iconRes, int color, float sp) {
        android.graphics.drawable.Drawable icon = ContextCompat.getDrawable(context, iconRes);
        if (icon == null) return;
        icon = icon.mutate();
        icon.setTint(color);
        int size = Math.round(android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, sp * 1.2f, context.getResources().getDisplayMetrics()));
        icon.setBounds(0, 0, size, size);
        view.setCompoundDrawablesRelative(icon, null, null, null);
        view.setCompoundDrawablePadding(dp(5));
    }

    /**
     * The line under a prompt that did not reach the agent: "Could not be sent" and a round "!" (or "May not have
     * arrived" and "?"). A tap offers sending it again, editing and deleting it.
     */
    @NonNull
    private View sendFailureLine(@NonNull ChatModels.Item item, @NonNull SendFailure failure) {
        int color = failure.unsure || failure.waiting ? UNSURE_COLOR : FAILED_COLOR;
        LinearLayout line = new LinearLayout(context);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        line.setPadding(dp(8), dp(5), dp(2), dp(5));
        TextView badge = new TextView(context);
        badge.setText(failure.waiting ? "\u2026" : failure.unsure ? "?" : "!");
        badge.setTextColor(0xFF1E1E22);
        badge.setTextSize(12f);
        badge.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setIncludeFontPadding(false);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(color);
        badge.setBackground(dot);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(18), dp(18));
        blp.setMarginEnd(dp(7));
        line.addView(badge, blp);
        TextView label = new TextView(context);
        label.setText(failure.label());
        label.setTextColor(color);
        label.setTextSize(Math.max(12.5f, fontSizeSp * 0.8f));
        line.addView(label);
        if (!failure.unsure) {
            // In plain sight, not only in the menu. A prompt that may still arrive has it in the menu alone: sent
            // again it could arrive twice
            TextView retry = lineButton(failure.waiting ? "Send now" : "Send again", R.drawable.ui_ic_refresh);
            retry.setOnClickListener(v -> {
                if (failedPromptListener != null) failedPromptListener.onRetryPrompt(item.id, item.text);
            });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMarginStart(dp(6));
            line.addView(retry, rlp);
        }
        android.widget.ImageButton delete = new android.widget.ImageButton(context);
        delete.setImageResource(R.drawable.ui_ic_delete);
        delete.setColorFilter(ContextCompat.getColor(context, R.color.ui_on_surface_variant));
        delete.setScaleType(ImageView.ScaleType.FIT_CENTER);
        delete.setPadding(dp(11), dp(9), dp(11), dp(9));
        GradientDrawable deleteMask = new GradientDrawable();
        deleteMask.setCornerRadius(dp(12));
        deleteMask.setColor(0xFF000000);
        delete.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(
            ColorUtils.setAlphaComponent(ContextCompat.getColor(context, R.color.ui_on_surface), 50)), null, deleteMask));
        delete.setContentDescription("Delete prompt");
        delete.setOnClickListener(v -> {
            if (failedPromptListener != null) failedPromptListener.onDeletePrompt(item.id, item.text);
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(40), dp(36));
        dlp.setMarginStart(dp(6));
        line.addView(delete, dlp);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(12));
        mask.setColor(0xFF000000);
        line.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, 60)), null, mask));
        line.setContentDescription(failure.label() + ". " + failure.reason + ". Tap for options");
        line.setOnClickListener(v -> {
            if (failedPromptListener != null) {
                failedPromptListener.onFailedPrompt(v, item.id, item.text, failure);
            }
        });
        return line;
    }

    /** Output lines a folded shell card shows. */
    private static final int SHELL_FOLDED_LINES = 12;
    /** Shell cards the user unfolded, by item id. */
    private final java.util.Set<String> expandedShells = new java.util.HashSet<>();

    /**
     * A {@code !} command the user ran in the agent's TUI: on the user's side,
     * a terminal-style card with the command and its output (folded when long).
     */
    private void bindShell(LinearLayout root, ChatModels.Item item, int accent, int fg, int muted) {
        root.setGravity(Gravity.END);
        boolean running = "running".equals(item.status);
        boolean failed = "error".equals(item.status);

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(0xFF15171C);
        bg.setStroke(dp(1), ColorUtils.setAlphaComponent(failed ? 0xFFE5484D : accent, 150));
        card.setBackground(bg);
        card.setPadding(dp(12), dp(9), dp(12), dp(10));

        // Header: "!" badge and the command
        LinearLayout head = new LinearLayout(context);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.TOP);
        TextView badge = new TextView(context);
        badge.setText("!");
        badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        badge.setTextSize(fontSizeSp - 1);
        badge.setTextColor(failed ? 0xFFFF6B6E : accent);
        badge.setPadding(0, 0, dp(8), 0);
        head.addView(badge);
        TextView cmd = new TextView(context);
        cmd.setText(item.text);
        cmd.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        cmd.setTextSize(fontSizeSp - 1);
        cmd.setTextColor(0xFFF2F2F5);
        cmd.setTextIsSelectable(true);
        cmd.setText(item.text, TextView.BufferType.SPANNABLE);
        markSearch(cmd, item);
        head.addView(cmd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(head);

        // The preview until "Show all" is tapped
        ChatModels.Item shown = expandedShells.contains(item.id) ? whole(item) : item;
        String out = shown.output == null ? "" : stripAnsi(shown.output).replaceAll("\\s+$", "");
        if (running || !out.isEmpty()) {
            View rule = new View(context);
            rule.setBackgroundColor(0x22FFFFFF);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
            rlp.topMargin = dp(8);
            rlp.bottomMargin = dp(7);
            card.addView(rule, rlp);

            TextView body = new TextView(context);
            body.setTypeface(Typeface.MONOSPACE);
            body.setTextSize(fontSizeSp - 2.5f);
            body.setLineSpacing(0f, 1.15f);
            body.setTextIsSelectable(true);
            if (running) {
                body.setText("running…");
                body.setTextColor(ColorUtils.setAlphaComponent(0xFFF2F2F5, 140));
                card.addView(body);
            } else {
                body.setTextColor(failed ? 0xFFFF9A9C : 0xFFC9CDD6);
                String[] lines = out.split("\n", -1);
                boolean foldable = item.shortened || lines.length > SHELL_FOLDED_LINES + 2;
                boolean expanded = expandedShells.contains(item.id);
                if (lines.length > SHELL_FOLDED_LINES && foldable && !expanded) {
                    StringBuilder head12 = new StringBuilder();
                    for (int i = 0; i < SHELL_FOLDED_LINES; i++) {
                        if (i > 0) head12.append('\n');
                        head12.append(lines[i]);
                    }
                    body.setText(head12);
                } else {
                    body.setText(out);
                }
                // Long lines scroll sideways instead of wrapping
                HorizontalScrollView hs = new HorizontalScrollView(context);
                hs.setHorizontalScrollBarEnabled(false);
                hs.addView(body);
                card.addView(hs);
                if (expanded) addRestLine(card, shown, 0xFFC9CDD6, accent);
                if (foldable) {
                    TextView more = new TextView(context);
                    more.setText(expanded ? "Show less"
                        : item.shortened ? "Show all" : "Show all " + lines.length + " lines");
                    more.setTextSize(12f);
                    more.setTextColor(accent);
                    more.setPadding(0, dp(6), 0, 0);
                    more.setOnClickListener(v -> {
                        if (!expandedShells.remove(item.id)) expandedShells.add(item.id);
                        int pos = positionOf(item.id);
                        if (pos >= 0) notifyItemChanged(pos);
                    });
                    card.addView(more);
                }
            }
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(dp(32));
        root.addView(card, lp);
    }

    private int positionOf(@NonNull String itemId) {
        for (int i = 0; i < rows.size(); i++) {
            ChatModels.Item item = rows.get(i).single;
            if (item != null && item.id.equals(itemId)) return i;
        }
        return -1;
    }

    /** Command output may carry colours; the card shows plain text. */
    @NonNull
    static String stripAnsi(@NonNull String s) {
        return s.replaceAll("\u001B\\[[0-9;?]*[ -/]*[@-~]|\u001B\\][^\u0007\u001B]*(\u0007|\u001B\\\\)", "");
    }

    private void bindSystem(LinearLayout root, ChatModels.Item item, int muted) {
        if (item.isAgentError()) {
            ChatErrorCard.bind(context, root, item, fontSizeSp,
                ContextCompat.getColor(context, R.color.ui_surface),
                ContextCompat.getColor(context, R.color.ui_on_surface), proseTypeface, this::linkifyPrompt);
            return;
        }
        // A compaction is a break in the conversation, drawn as a divider; other notices are task outcomes
        if (item.status != null && !ChatModels.COMPACTED.equals(item.status)) {
            bindTaskNotice(root, item, muted);
            return;
        }
        root.setGravity(Gravity.CENTER);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(4), dp(8), dp(4));

        int lineColor = ColorUtils.setAlphaComponent(muted, 55);
        View leftLine = new View(context);
        leftLine.setBackgroundColor(lineColor);
        row.addView(leftLine, new LinearLayout.LayoutParams(0, dp(1), 1f));

        TextView tv = new TextView(context);
        tv.setText(item.text.isEmpty() ? "Conversation compacted" : item.text);
        tv.setTextColor(ColorUtils.setAlphaComponent(muted, 190));
        tv.setTextSize(11.5f);
        tv.setPadding(dp(10), 0, dp(10), 0);
        row.addView(tv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View rightLine = new View(context);
        rightLine.setBackgroundColor(lineColor);
        row.addView(rightLine, new LinearLayout.LayoutParams(0, dp(1), 1f));

        root.addView(row, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /**
     * A background task's notice: a dot in its outcome's colour and the summary, like Claude's own line. The dot
     * stands on the summary's first line, however many it wraps to.
     */
    private void bindTaskNotice(LinearLayout root, ChatModels.Item item, int muted) {
        root.setGravity(Gravity.START);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(2), dp(8), dp(2));
        TextView tv = new TextView(context);
        tv.setText(item.text);
        tv.setTextColor(ColorUtils.setAlphaComponent(muted, 220));
        tv.setTextSize(Math.max(12f, fontSizeSp * 0.78f));
        // Aligned by baseline: the dot's is where its middle lands in the middle of the first line's glyphs
        android.graphics.Paint.FontMetricsInt line = tv.getPaint().getFontMetricsInt();
        int size = dp(8);
        int baseline = Math.round(size / 2f - (line.ascent + line.descent) / 2f);
        View dot = new View(context) {
            @Override
            public int getBaseline() {
                return baseline;
            }
        };
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(taskNoticeColor(item.status, muted));
        dot.setBackground(d);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(size, size);
        dotLp.setMarginEnd(dp(10));
        row.addView(dot, dotLp);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    static int taskNoticeColor(@Nullable String status, int muted) {
        if ("ok".equals(status)) return 0xFF5FB97A;
        if ("failed".equals(status)) return ChatNoticeCard.ERROR_COLOR;
        return ColorUtils.setAlphaComponent(muted, 160);
    }

    private void bindAssistant(LinearLayout root, ChatModels.Item item, int fg, int muted, int shelf,
                               boolean actions) {
        root.setGravity(Gravity.START);
        if (!item.text.isEmpty()) {
            // From any spot that is not text; the message is its Markdown source, tables included
            withMenu(root, item, null);
            for (ChatMarkdownTables.Block block : ChatMarkdownTables.split(item.text)) {
                if (block.isTable()) {
                    root.addView(buildTable(block, fg, item), new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                } else if (block.isCode()) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.topMargin = dp(6);
                    lp.bottomMargin = dp(8);
                    root.addView(block.isMermaid() ? buildDiagram(block, fg, muted, shelf, item)
                        : buildCode(block, fg, muted, shelf, item), lp);
                } else if (block.isMath()) {
                    root.addView(buildMath(block, fg, item), new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                } else if (!block.source.trim().isEmpty()) {
                    TextView prose = proseView(block.source, fg);
                    markSearch(prose, item);
                    root.addView(prose, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
        }
        addImageStrip(root, item.images, dp(8));
        if (actions) root.addView(answerActions(item.text, muted));
    }

    /** Copy, quote and share, quietly under an answer. */
    private View answerActions(@NonNull String text, int muted) {
        LinearLayout bar = new LinearLayout(context);
        // The icons, not their touch areas, line up with the text
        bar.setTranslationX(-dp(12));
        int color = ColorUtils.setAlphaComponent(muted, 210);
        ImageView copy = actionButton(R.drawable.ui_ic_copy, "Copy answer", color, dp(40));
        copy.setOnClickListener(v -> copyWithTick(copy, "message", text));
        bar.addView(copy);
        ImageView quote = actionButton(R.drawable.ui_ic_quote, "Quote in reply", color, dp(40));
        quote.setOnClickListener(v -> {
            if (messageListener != null) messageListener.onQuote(text);
        });
        bar.addView(quote);
        ImageView share = actionButton(R.drawable.ui_ic_share, "Share answer", color, dp(40));
        share.setOnClickListener(v -> {
            if (messageListener != null) messageListener.onShare(text);
        });
        bar.addView(share);
        return bar;
    }

    private ImageView actionButton(int icon, @NonNull String label, int color, int height) {
        ImageView button = new ImageView(context);
        button.setImageResource(icon);
        button.setImageTintList(android.content.res.ColorStateList.valueOf(color));
        button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int side = (dp(44) - dp(18)) / 2;
        int top = (height - dp(18)) / 2;
        button.setPadding(side, top, side, top);
        button.setContentDescription(label);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(12));
        mask.setColor(Color.BLACK);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, 60)), null, mask));
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(44), height));
        return button;
    }

    /** Copies and says so with a tick in place of the icon for a moment. */
    private void copyWithTick(@NonNull ImageView button, @NonNull String label, @NonNull String text) {
        if (!copyToClipboard(label, text)) return;
        button.setImageResource(R.drawable.ui_ic_check);
        button.announceForAccessibility("Copied");
        button.postDelayed(() -> button.setImageResource(R.drawable.ui_ic_copy), 1500);
    }

    /** A file that went with a prompt and has no picture. */
    private View fileChip(@NonNull String name, int color) {
        TextView chip = new TextView(context);
        chip.setText(name);
        chip.setTextColor(color);
        chip.setTextSize(Math.max(12f, fontSizeSp - 1.5f));
        chip.setSingleLine(true);
        chip.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(8), dp(5), dp(10), dp(5));
        android.graphics.drawable.Drawable icon = androidx.appcompat.content.res.AppCompatResources
            .getDrawable(context, R.drawable.ui_ic_article);
        if (icon != null) {
            icon = icon.mutate();
            icon.setTint(color);
            icon.setBounds(0, 0, dp(16), dp(16));
            chip.setCompoundDrawablesRelative(icon, null, null, null);
            chip.setCompoundDrawablePadding(dp(6));
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(9));
        bg.setColor(ColorUtils.setAlphaComponent(color, 28));
        chip.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(2);
        lp.bottomMargin = dp(2);
        chip.setLayoutParams(lp);
        chip.setContentDescription("File " + name);
        return chip;
    }

    /** The menu of the message that {@code view} holds: a long press on it, or "Message menu" for a selection within. */
    private void withMenu(@NonNull View view, @NonNull ChatModels.Item item, @Nullable Runnable onSelect) {
        view.setOnLongClickListener(v -> showMessageMenu(view, item, onSelect));
        view.setTag(R.id.chat_message_menu, (Runnable) () -> showMessageMenu(view, item, null));
    }

    @Nullable
    private static Runnable menuAround(@NonNull View view) {
        for (android.view.ViewParent p = view.getParent(); p instanceof View; p = p.getParent()) {
            Object menu = ((View) p).getTag(R.id.chat_message_menu);
            if (menu instanceof Runnable) return (Runnable) menu;
        }
        return null;
    }

    private boolean showMessageMenu(@NonNull View anchor, @NonNull ChatModels.Item item) {
        return showMessageMenu(anchor, item, null);
    }

    private boolean showMessageMenu(@NonNull View anchor, @NonNull ChatModels.Item item, @Nullable Runnable onSelect) {
        String text = item.kind == ChatModels.Kind.USER ? ChatUploadPaths.words(item.text) : item.text;
        boolean editable = messageListener != null && item.kind == ChatModels.Kind.USER
            && !item.id.startsWith("optimistic-");
        ChatMessageMenu.show(context, anchor, () -> copyToClipboard("message", text), onSelect,
            messageListener == null ? null : () -> messageListener.onQuote(text),
            messageListener == null ? null : () -> messageListener.onShare(text),
            editable ? () -> messageListener.onEdit(item.id, item.text) : null,
            messageListener != null && item.kind == ChatModels.Kind.USER && !text.trim().isEmpty()
                ? () -> messageListener.onSavePrompt(text) : null);
        return true;
    }

    /** Adds "Quote", and "Message menu", to the toolbar of a selection in {@code tv}. */
    private void quoteSelection(@NonNull TextView tv) {
        quoteSelection(tv, null);
    }

    /** A message's text in a dialog, to select a part of it. */
    @androidx.annotation.VisibleForTesting
    void showSelectable(@NonNull String text) {
        androidx.appcompat.app.AlertDialog dialog = dev.pschmitt.termux.shared.interact.DialogUtils.builder(context)
            .setTitle("Select text")
            .setMessage(text)
            .setPositiveButton("Done", null)
            .show();
        TextView message = dialog.findViewById(android.R.id.message);
        if (message == null) return;
        message.setTextIsSelectable(true);
        quoteSelection(message, dialog::dismiss);
    }

    private void quoteSelection(@NonNull TextView tv, @Nullable Runnable onQuoted) {
        tv.setCustomSelectionActionModeCallback(new android.view.ActionMode.Callback() {
            @Override
            public boolean onCreateActionMode(android.view.ActionMode mode, android.view.Menu menu) {
                if (messageListener != null) {
                    menu.add(android.view.Menu.NONE, R.id.chat_quote_selection, 1, "Quote")
                        .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
                }
                if (menuAround(tv) != null) {
                    // After the system's own
                    menu.add(android.view.Menu.NONE, R.id.chat_message_menu, 200, "Message menu")
                        .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_NEVER);
                }
                return true;
            }

            @Override
            public boolean onPrepareActionMode(android.view.ActionMode mode, android.view.Menu menu) {
                return false;
            }

            @Override
            public boolean onActionItemClicked(android.view.ActionMode mode, android.view.MenuItem menuItem) {
                if (menuItem.getItemId() == R.id.chat_message_menu) {
                    Runnable menu = menuAround(tv);
                    mode.finish();
                    if (menu != null) menu.run();
                    return true;
                }
                if (menuItem.getItemId() != R.id.chat_quote_selection) return false;
                int a = Math.min(tv.getSelectionStart(), tv.getSelectionEnd());
                int b = Math.max(tv.getSelectionStart(), tv.getSelectionEnd());
                if (a >= 0 && b > a && messageListener != null) {
                    messageListener.onQuote(tv.getText().subSequence(a, b).toString());
                }
                mode.finish();
                if (onQuoted != null) onQuoted.run();
                return true;
            }

            @Override
            public void onDestroyActionMode(android.view.ActionMode mode) { }
        });
    }

    /** A fenced code block: its language and a copy button over the code, which scrolls sideways. */
    private View buildCode(ChatMarkdownTables.Block block, int fg, int muted, int shelf, ChatModels.Item item) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ColorUtils.setAlphaComponent(shelf, 210));
        bg.setCornerRadius(dp(10));
        box.setBackground(bg);

        LinearLayout head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(12), 0, 0, 0);
        TextView language = new TextView(context);
        language.setText(block.language.isEmpty() ? "code" : block.language);
        language.setTextColor(muted);
        language.setTextSize(Math.max(11f, fontSizeSp * 0.75f));
        language.setSingleLine();
        head.addView(language, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView copy = actionButton(R.drawable.ui_ic_copy, "Copy code", muted, dp(36));
        copy.setOnClickListener(v -> copyWithTick(copy, "code", block.code));
        head.addView(copy);
        box.addView(head);

        android.widget.HorizontalScrollView scroller = new android.widget.HorizontalScrollView(context);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
        TextView code = new TextView(context);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextSize(Math.max(11f, fontSizeSp * 0.85f));
        code.setTextColor(fg);
        code.setLineSpacing(0f, 1.2f);
        code.setPadding(dp(12), 0, dp(12), dp(12));
        code.setTextIsSelectable(true);
        code.setText(block.code, TextView.BufferType.SPANNABLE);
        quoteSelection(code);
        markSearch(code, item);
        scroller.addView(code, new android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(scroller, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    /** A Mermaid diagram: its picture once it is drawn, and the code behind a button; tap it to zoom. */
    private View buildDiagram(ChatMarkdownTables.Block block, int fg, int muted, int shelf, ChatModels.Item item) {
        LinearLayout box = (LinearLayout) buildCode(block, fg, muted, shelf, item);
        LinearLayout head = (LinearLayout) box.getChildAt(0);
        TextView label = (TextView) head.getChildAt(0);
        View code = box.getChildAt(1);
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        boolean night = ColorUtils.calculateLuminance(surface) < 0.5;
        int background = ColorUtils.compositeColors(ColorUtils.setAlphaComponent(shelf, 210), surface);
        ChatMermaid.render(context, block.code, night, background, (diagram, error) -> {
            if (diagram == null) {
                label.setText("mermaid · not drawn: " + error);
                label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                return;
            }
            label.setText("diagram");
            ImageView picture = new ImageView(context);
            picture.setImageBitmap(diagram.bitmap);
            picture.setAdjustViewBounds(true);
            picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
            // Not bigger than it was meant, nor taller than most of a screen
            picture.setMaxWidth(dp(diagram.widthDp));
            picture.setMaxHeight(dp(440));
            picture.setContentDescription("Diagram. Tap to zoom");
            picture.setOnClickListener(v -> ChatImageViewerDialog.showLocal(context,
                java.util.Collections.singletonList(diagram.png), 0));
            picture.setOnLongClickListener(v -> showMessageMenu(box, item));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            lp.setMargins(dp(4), 0, dp(4), dp(8));
            box.addView(picture, lp);
            code.setVisibility(View.GONE);
            ImageView toggle = actionButton(R.drawable.ui_ic_tool_terminal, "Show the code", muted, dp(36));
            toggle.setOnClickListener(v -> {
                boolean toCode = code.getVisibility() != View.VISIBLE;
                code.setVisibility(toCode ? View.VISIBLE : View.GONE);
                picture.setVisibility(toCode ? View.GONE : View.VISIBLE);
                label.setText(toCode ? block.language : "diagram");
                toggle.setImageResource(toCode ? R.drawable.ui_ic_photo_library : R.drawable.ui_ic_tool_terminal);
                toggle.setContentDescription(toCode ? "Show the diagram" : "Show the code");
            });
            head.addView(toggle, 1);
        });
        return box;
    }

    /** A formula on lines of its own; a wide one scrolls sideways. Until it is drawn its source stands there. */
    private View buildMath(ChatMarkdownTables.Block block, int fg, ChatModels.Item item) {
        android.widget.HorizontalScrollView scroller = new android.widget.HorizontalScrollView(context);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroller.setFillViewport(true);
        scroller.setPadding(0, dp(6), 0, dp(8));
        android.widget.FrameLayout frame = new android.widget.FrameLayout(context);
        TextView source = new TextView(context);
        source.setTypeface(Typeface.MONOSPACE);
        source.setTextSize(Math.max(11f, fontSizeSp * 0.85f));
        source.setTextColor(fg);
        source.setTextIsSelectable(true);
        source.setText(block.math, TextView.BufferType.SPANNABLE);
        quoteSelection(source);
        markSearch(source, item);
        frame.addView(source, new android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START));
        scroller.addView(frame, new android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        float size = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
            fontSizeSp * 1.1f, context.getResources().getDisplayMetrics());
        ChatMath.render(context, block.math, true, size, fg, drawn -> {
            if (drawn == null) return;
            ImageView picture = new ImageView(context);
            picture.setImageBitmap(drawn.bitmap);
            picture.setScaleType(ImageView.ScaleType.CENTER);
            picture.setContentDescription("Formula: " + block.math);
            picture.setOnLongClickListener(v -> copyToClipboard("formula", block.math));
            frame.removeView(source);
            frame.addView(picture, new android.widget.FrameLayout.LayoutParams(
                drawn.bitmap.getWidth(), drawn.bitmap.getHeight(), Gravity.CENTER_HORIZONTAL));
        });
        return scroller;
    }

    private boolean copyToClipboard(String label, String text) {
        android.content.ClipboardManager cm =
            (android.content.ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return false;
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text));
        return true;
    }

    private TextView proseView(String markdown, int fg) {
        TextView tv = new TextView(context);
        tv.setTextColor(fg);
        tv.setTextSize(fontSizeSp);
        if (proseTypeface != null) tv.setTypeface(proseTypeface);
        tv.setLineSpacing(0f, 1.38f);
        tv.setTextIsSelectable(true);
        setProse(tv, markdown, fg);
        quoteSelection(tv);
        // Selectable text gets a movement method that ignores link taps, and Markwon keeps a movement
        // method it finds: without this, file paths and URLs render as links but cannot be tapped.
        // Long-press selection still works with LinkMovementMethod.
        tv.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
        return tv;
    }

    /** Markdown with its links, file paths and formulas. */
    private void setProse(@NonNull TextView tv, @NonNull String markdown, int fg) {
        ChatMath.Extracted math = ChatMath.extract(markdown);
        android.text.Spanned parsed = markwon.toMarkdown(linkifyFilePaths(math.markdown));
        markwon.setParsedMarkdown(tv, ChatMath.restore(parsed, math.sources));
        if (!math.sources.isEmpty()) ChatMath.draw(tv, fg);
    }

    /** A table as a grid in a horizontal scroller: wide tables scroll sideways instead of being squeezed. */
    private View buildTable(ChatMarkdownTables.Block block, int fg, ChatModels.Item item) {
        android.widget.HorizontalScrollView scroller = new android.widget.HorizontalScrollView(context);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
        android.widget.TableLayout table = new android.widget.TableLayout(context);
        int border = ColorUtils.setAlphaComponent(fg, 60);
        int headerBg = ColorUtils.setAlphaComponent(fg, 28);
        int zebraBg = ColorUtils.setAlphaComponent(fg, 10);
        GradientDrawable frame = new GradientDrawable();
        frame.setStroke(dp(1), border);
        frame.setCornerRadius(dp(6));
        table.setBackground(frame);
        table.setShowDividers(LinearLayout.SHOW_DIVIDER_NONE);
        addTableRow(table, block.header, block.align, fg, headerBg, border, true, item);
        for (int r = 0; r < block.rows.size(); r++) {
            addTableRow(table, block.rows.get(r), block.align, fg, r % 2 == 1 ? zebraBg : Color.TRANSPARENT,
                border, false, item);
        }
        scroller.addView(table, new android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroller.setPadding(0, dp(4), 0, dp(6));
        scroller.setClipToPadding(false);
        // Long-press on the table frame (outside the selectable cells) copies the table's Markdown.
        table.setOnLongClickListener(v -> copyToClipboard("table", block.source));
        return scroller;
    }

    private void addTableRow(android.widget.TableLayout table, List<String> cells, int[] align, int fg,
                             int bg, int border, boolean header, ChatModels.Item item) {
        android.widget.TableRow row = new android.widget.TableRow(context);
        row.setBackgroundColor(bg);
        for (int c = 0; c < cells.size(); c++) {
            TextView tv = new TextView(context);
            tv.setTextColor(fg);
            tv.setTextSize(Math.max(11f, fontSizeSp - 1.5f));
            if (proseTypeface != null) tv.setTypeface(proseTypeface);
            if (header) tv.setTypeface(tv.getTypeface(), Typeface.BOLD);
            tv.setLineSpacing(0f, 1.2f);
            tv.setPadding(dp(10), dp(6), dp(10), dp(6));
            tv.setMaxWidth(dp(280));
            tv.setGravity(align[c] == ChatMarkdownTables.RIGHT ? Gravity.END
                : align[c] == ChatMarkdownTables.CENTER ? Gravity.CENTER_HORIZONTAL : Gravity.START);
            tv.setTextIsSelectable(true);
            setProse(tv, cells.get(c), fg);
            quoteSelection(tv);
            markSearch(tv, item);
            tv.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
            android.widget.TableRow.LayoutParams lp = new android.widget.TableRow.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
            if (c > 0) {
                LinearLayout cell = new LinearLayout(context);
                cell.setOrientation(LinearLayout.HORIZONTAL);
                View line = new View(context);
                line.setBackgroundColor(border);
                cell.addView(line, new LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT));
                cell.addView(tv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                row.addView(cell, lp);
            } else {
                row.addView(tv, lp);
            }
        }
        table.addView(row, new android.widget.TableLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (header) {
            View rule = new View(context);
            rule.setBackgroundColor(border);
            table.addView(rule, new android.widget.TableLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        }
    }

    private static final Pattern INLINE_FILE_CODE = Pattern.compile(
        "(?<!\\[)`((?:~/?|/|\\./|\\.\\./|[A-Za-z0-9._-]+/)[A-Za-z0-9._@+~/-]+\\.[A-Za-z0-9]{1,8}(?::\\d+(?:[:-]\\d+)?|#L\\d+(?:-L?\\d+)?)?)`(?!\\])");

    private static final Pattern BARE_ABS_FILE_PATH = Pattern.compile(
        "(?<![A-Za-z0-9_./:-])((?:/(?:home|tmp|var|etc|nix|opt|srv|data|mnt|run)/|~/)[A-Za-z0-9._@+~/-]+\\.[A-Za-z0-9]{1,8}(?::\\d+(?:[:-]\\d+)?|#L\\d+(?:-L?\\d+)?)?)");

    /**
     * Auto-detects file paths mentioned by agents in inline code spans (e.g. {@code `src/foo.rs:42`})
     * or bare absolute/home paths in prose (e.g. {@code /tmp/out.log}, {@code ~/.config/foo.yaml})
     * and wraps them as clickable {@code file://} links so tapping opens {@link ChatFilePreviewDialog}.
     * Skips fenced code blocks and existing markdown links.
     */
    @NonNull
    static String linkifyFilePaths(@NonNull String markdown) {
        if (markdown.isEmpty() || markdown.indexOf('/') < 0) return markdown;
        String[] lines = markdown.split("\n", -1);
        StringBuilder out = new StringBuilder(markdown.length() + 64);
        boolean inFence = false;
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) out.append('\n');
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                inFence = !inFence;
                out.append(line);
                continue;
            }
            if (inFence) {
                out.append(line);
                continue;
            }
            out.append(linkifyLineFilePaths(line));
        }
        return out.toString();
    }

    @NonNull
    private static String linkifyLineFilePaths(@NonNull String line) {
        if (line.indexOf('/') < 0) return line;
        // 1. Convert inline code spans containing file paths (not already inside [...](...))
        StringBuffer step1 = new StringBuffer();
        Matcher m1 = INLINE_FILE_CODE.matcher(line);
        while (m1.find()) {
            String path = m1.group(1);
            if (path == null || path.contains("://") || isAlreadyInMarkdownLink(line, m1.start())) {
                m1.appendReplacement(step1, Matcher.quoteReplacement(m1.group(0)));
            } else {
                String href = "file://" + path;
                m1.appendReplacement(step1, Matcher.quoteReplacement("[`" + path + "`](" + href + ")"));
            }
        }
        m1.appendTail(step1);
        String afterCode = step1.toString();

        // 2. Convert bare absolute/home file paths outside markdown links and inline code spans
        StringBuffer step2 = new StringBuffer();
        Matcher m2 = BARE_ABS_FILE_PATH.matcher(afterCode);
        while (m2.find()) {
            String path = m2.group(1);
            if (path == null || isInsideCodeOrLink(afterCode, m2.start())) {
                m2.appendReplacement(step2, Matcher.quoteReplacement(m2.group(0)));
            } else {
                String href = "file://" + path;
                m2.appendReplacement(step2, Matcher.quoteReplacement("[" + path + "](" + href + ")"));
            }
        }
        m2.appendTail(step2);
        return step2.toString();
    }

    private static boolean isAlreadyInMarkdownLink(@NonNull String line, int pos) {
        int openBracket = line.lastIndexOf('[', pos);
        if (openBracket < 0) return false;
        int closeBracket = line.indexOf(']', openBracket);
        return closeBracket > pos && closeBracket + 1 < line.length() && line.charAt(closeBracket + 1) == '(';
    }

    private static boolean isInsideCodeOrLink(@NonNull String line, int pos) {
        boolean inCode = false;
        for (int i = 0; i < pos; i++) {
            if (line.charAt(i) == '`') inCode = !inCode;
        }
        if (inCode) return true;
        if (isAlreadyInMarkdownLink(line, pos)) return true;
        int openParen = line.lastIndexOf("](", pos);
        if (openParen >= 0) {
            int closeParen = line.indexOf(')', openParen + 2);
            return closeParen < 0 || closeParen > pos;
        }
        return false;
    }

    private void bindActivityGroup(LinearLayout root, String groupId, List<ChatModels.Item> items,
                                   int fg, int muted, int shelf, int position) {
        root.setGravity(Gravity.START);
        ChatToolLook.Style style = new ChatToolLook.Style(context, fg, muted, shelf, fontSizeSp, proseTypeface);

        if (items.size() == 1) {
            // A single step needs no line over it
            bindActivityEntry(root, items.get(0), style, true, position);
        } else {
            boolean open = expandedIds.contains(groupId);
            root.addView(ChatToolLook.over(style, items, open, () -> toggleExpand(groupId, position)),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (open) {
                LinearLayout railWrap = new LinearLayout(context);
                railWrap.setOrientation(LinearLayout.HORIZONTAL);
                railWrap.setPadding(dp(6), dp(2), 0, dp(4));
                View rail = new View(context);
                rail.setBackgroundColor(style.edge);
                LinearLayout.LayoutParams railLp = new LinearLayout.LayoutParams(dp(2), ViewGroup.LayoutParams.MATCH_PARENT);
                railLp.setMarginEnd(dp(6));
                railWrap.addView(rail, railLp);
                LinearLayout list = new LinearLayout(context);
                list.setOrientation(LinearLayout.VERTICAL);
                for (ChatModels.Item child : items) bindActivityEntry(list, child, style, false, position);
                railWrap.addView(list, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                root.addView(railWrap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }

        // What the agent looked at or sent is there without opening anything
        for (ChatToolLook.Pictures pictures : ChatToolLook.pictures(items)) {
            if (!pictures.caption.isEmpty()) {
                TextView caption = new TextView(context);
                caption.setText(pictures.caption);
                caption.setTextColor(fg);
                caption.setTextSize(fontSizeSp);
                if (proseTypeface != null) caption.setTypeface(proseTypeface);
                caption.setPadding(0, dp(6), 0, 0);
                root.addView(caption, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            addImageStrip(root, pictures.images, dp(4));
        }
    }

    private void bindActivityEntry(LinearLayout parent, ChatModels.Item item, ChatToolLook.Style style, boolean alone, int position) {
        boolean open = expandedIds.contains(item.id);
        parent.addView(ChatToolLook.row(style, item, open, alone, () -> toggleExpand(item.id, position)),
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        String failure = open ? null : failureLine(item);
        if (failure != null) {
            // What went wrong, readable without opening the entry (Claude's "⎿ Couldn't write file")
            TextView why = new TextView(context);
            why.setText("⎿  " + failure);
            why.setTextColor(style.failed);
            why.setTextSize(style.sp);
            why.setMaxLines(2);
            why.setEllipsize(TextUtils.TruncateAt.END);
            why.setPadding(dp(12), 0, dp(6), dp(5));
            why.setOnClickListener(v -> toggleExpand(item.id, position));
            parent.addView(why, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (!open) return;

        ChatModels.Item shown = whole(item);
        LinearLayout detail = ChatToolLook.well(style);
        if (item.kind == ChatModels.Kind.THINKING) {
            TextView body = new TextView(context);
            body.setText(item.text);
            body.setTextColor(style.quiet);
            body.setTextSize(style.sp);
            body.setTextIsSelectable(true);
            detail.addView(body);
        } else if (item.kind == ChatModels.Kind.DIFF) {
            HorizontalScrollView hsv = new HorizontalScrollView(context);
            TextView diffView = new TextView(context);
            diffView.setText(styleDiff(shown.text, style));
            diffView.setTextSize(style.sp * 0.89f);
            diffView.setTypeface(Typeface.MONOSPACE);
            diffView.setTextIsSelectable(true);
            hsv.addView(diffView);
            detail.addView(hsv);
        } else {
            if (shown.input != null && !shown.input.isEmpty()) {
                ChatToolLook.Command command = ChatToolLook.command(shown.name, shown.input);
                detail.addView(codeBlock(command.text, style.text, style.sp * 0.89f));
                if (!command.rest.isEmpty()) detail.addView(codeBlock(command.rest, style.quiet, style.sp * 0.89f));
            }
            if (shown.output != null && !shown.output.isEmpty()) {
                TextView outView = codeBlock(shown.output, style.quiet, style.sp * 0.89f);
                if (detail.getChildCount() > 0) {
                    View line = new View(context);
                    line.setBackgroundColor(style.edge);
                    LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                    lineLp.topMargin = lineLp.bottomMargin = dp(8);
                    detail.addView(line, lineLp);
                }
                detail.addView(outView);
            }
        }
        addRestLine(detail, shown, style.quiet, style.failed);
        // Images it only names; the others stand below all steps, opened or not
        if (!ChatToolLook.pictured(item)) addImageStrip(detail, item.images, dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(2);
        lp.bottomMargin = dp(6);
        // Nothing to show yet, such as a call that just began
        if (detail.getChildCount() > 0) parent.addView(detail, lp);
    }

    /** The first line of a failed tool's output ("Couldn't write file"), or null. */
    @Nullable
    static String failureLine(@NonNull ChatModels.Item item) {
        if (!"error".equals(item.status) || item.output == null) return null;
        for (String line : stripAnsi(item.output).split("\n")) {
            String t = line.trim().replaceFirst("^[⎿└│\\s]+", "").trim();
            if (!t.isEmpty()) return t.length() > 160 ? t.substring(0, 160) + "…" : t;
        }
        return null;
    }

    static String shortToolName(String name) {
        String n = name.startsWith("default_api:") ? name.substring("default_api:".length()) : name;
        if (n.startsWith("mcp__")) {
            String rest = n.substring("mcp__".length());
            String[] parts = rest.split("__");
            if (parts.length >= 2) {
                String server = parts[0];
                if (server.startsWith("plugin_hm_")) server = server.substring("plugin_hm_".length());
                else if (server.startsWith("plugin_")) server = server.substring("plugin_".length());
                return server + "/" + parts[1];
            }
            return rest;
        }
        return n;
    }

    static String cleanSummary(String summary) {
        int colon = summary.indexOf(':');
        if (colon > 0) {
            String prefix = summary.substring(0, colon);
            String cleaned = shortToolName(prefix);
            if (!cleaned.equals(prefix)) {
                return cleaned + summary.substring(colon);
            }
        }
        return summary;
    }

    private void addImageStrip(LinearLayout parent, List<ChatModels.ImageRef> images, int topMargin) {
        addImageStrip(parent, images, topMargin, false);
    }

    /** The width thumbnails are fetched at. */
    static final int THUMB_WIDTH = 720;

    /** {@code large}: the prompt is only images, so they get the room text would have had. */
    private void addImageStrip(LinearLayout parent, List<ChatModels.ImageRef> images, int topMargin, boolean large) {
        if (images.isEmpty() || client == null) return;
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (ChatModels.ImageRef img : images) {
            ImageView iv = new ImageView(context);
            iv.setContentDescription("Image");
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setClipToOutline(true);
            GradientDrawable frame = new GradientDrawable();
            frame.setCornerRadius(dp(10));
            frame.setColor(0x22888888);
            iv.setBackground(frame);
            int w = large ? (images.size() == 1 ? dp(240) : dp(200)) : dp(180);
            int h = large ? (images.size() == 1 ? dp(240) : dp(160)) : dp(120);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
            lp.setMarginEnd(dp(8));
            row.addView(iv, lp);
            if (img.url.startsWith(LOCAL_IMAGE)) {
                Bitmap local = localImage(img.url);
                if (local != null) iv.setImageBitmap(local);
                String ref = img.url.substring(LOCAL_IMAGE.length());
                int colon = ref.lastIndexOf(':');
                iv.setOnClickListener(v -> {
                    if (ownImageClickListener != null) {
                        ownImageClickListener.onOwnImageClick(ref.substring(0, colon),
                            Integer.parseInt(ref.substring(colon + 1)));
                    }
                });
                continue;
            }
            iv.setOnClickListener(v -> {
                List<String> all = collectAllImageUrls();
                int idx = all.indexOf(img.url);
                if (idx < 0) {
                    all = java.util.Collections.singletonList(img.url);
                    idx = 0;
                }
                imageClickListener.onImageClick(all, idx);
            });
            client.loadBitmap(img.url, THUMB_WIDTH, new ChatClient.Callback<Bitmap>() {
                @Override
                public void onSuccess(Bitmap result) {
                    iv.setImageBitmap(result);
                }
                @Override
                public void onError(@NonNull String message) { }
                @Override
                public void onNotFound(@NonNull String body, @NonNull String message) {
                    // The file is gone: no empty frame for it
                    iv.setVisibility(View.GONE);
                }
            });
        }
        scroll.addView(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        parent.addView(scroll, lp);
    }

    private TextView codeBlock(String text, int color, float sp) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(sp);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        return tv;
    }

    private static CharSequence styleDiff(String diff, ChatToolLook.Style style) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (String line : diff.split("\n")) {
            int start = sb.length();
            sb.append(line).append('\n');
            int end = sb.length();
            if (line.startsWith("+") && !line.startsWith("+++")) {
                sb.setSpan(new ForegroundColorSpan(style.added), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(ColorUtils.setAlphaComponent(style.added, 0x22)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (line.startsWith("-") && !line.startsWith("---")) {
                sb.setSpan(new ForegroundColorSpan(style.failed), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(ColorUtils.setAlphaComponent(style.failed, 0x22)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                sb.setSpan(new ForegroundColorSpan(style.text), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        if (sb.length() > 0) sb.delete(sb.length() - 1, sb.length());
        return sb;
    }

    /**
     * Opens the newest running tool call: expands it, and the group it sits in,
     * so its command and output show. Returns its row's position, or -1 when
     * nothing runs.
     */
    int revealRunning() {
        for (int i = rows.size() - 1; i >= 0; i--) {
            DisplayRow row = rows.get(i);
            ChatModels.Item hit = null;
            if (row.single != null && isRunningTool(row.single)) {
                hit = row.single;
            } else if (row.activity != null) {
                for (int j = row.activity.size() - 1; j >= 0 && hit == null; j--) {
                    if (isRunningTool(row.activity.get(j))) hit = row.activity.get(j);
                }
                if (hit != null && row.activity.size() > 1) expandedIds.add(row.id);
            }
            if (hit != null) {
                expandedIds.add(hit.id);
                notifyItemChanged(i);
                return i;
            }
        }
        return -1;
    }

    private static boolean isRunningTool(ChatModels.Item item) {
        return item.kind == ChatModels.Kind.TOOL_CALL && "running".equals(item.status);
    }

    /** Where opened previews get their whole text; without it they stay previews. */
    void setFullItemLoader(@NonNull ChatFullItems.Loader loader) {
        fullItems = new ChatFullItems(loader, this::itemChanged);
    }

    private void itemChanged(@NonNull String itemId) {
        for (int i = 0; i < rows.size(); i++) {
            DisplayRow row = rows.get(i);
            boolean here = row.single != null && row.single.id.equals(itemId);
            if (row.activity != null) for (ChatModels.Item item : row.activity) here |= item.id.equals(itemId);
            if (here) notifyItemChanged(i);
        }
    }

    /** The whole of an opened item when it is here, else its preview while the rest is fetched. */
    @NonNull
    private ChatModels.Item whole(@NonNull ChatModels.Item item) {
        if (!item.shortened || fullItems == null) return item;
        ChatModels.Item full = fullItems.get(item);
        if (full != null) return full;
        fullItems.want(item);
        return item;
    }

    /** Under a preview: that the rest is on its way, or a way to ask for it again. */
    private void addRestLine(@NonNull LinearLayout parent, @NonNull ChatModels.Item item, int color, int accent) {
        if (!item.shortened || fullItems == null) return;
        boolean failed = fullItems.hasFailed(item);
        TextView rest = new TextView(context);
        rest.setText(failed ? "Could not load the rest. Tap to try again" : "Loading the rest…");
        rest.setTextSize(12f);
        rest.setTextColor(failed ? accent : color);
        rest.setPadding(0, dp(6), 0, 0);
        if (failed) rest.setOnClickListener(v -> {
            fullItems.retry(item);
            itemChanged(item.id);
        });
        parent.addView(rest);
    }

    private void toggleExpand(String id, int position) {
        if (!expandedIds.remove(id)) expandedIds.add(id);
        notifyItemChanged(position);
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final LinearLayout container;

        Holder(@NonNull LinearLayout container) {
            super(container);
            this.container = container;
        }
    }

    /** Soft rounded pill span for inline code & commit hashes (Claude Android app style). */
    private static final class InlineCodePillSpan extends ReplacementSpan {
        private final int bgColor;
        private final int textColor;
        private final float radius;
        private final float padH;

        InlineCodePillSpan(int bgColor, int textColor, float radius, float padH) {
            this.bgColor = bgColor;
            this.textColor = textColor;
            this.radius = radius;
            this.padH = padH;
        }

        private void configurePaint(Paint paint) {
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextSize(paint.getTextSize() * 0.90f);
        }

        private static int trimStart(CharSequence text, int start, int end) {
            int s = start;
            while (s < end && (text.charAt(s) == '\u00a0' || text.charAt(s) == ' ')) s++;
            return s;
        }

        private static int trimEnd(CharSequence text, int start, int end) {
            int e = end;
            while (e > start && (text.charAt(e - 1) == '\u00a0' || text.charAt(e - 1) == ' ')) e--;
            return e;
        }

        @Override
        public int getSize(@NonNull Paint paint, CharSequence text, int start, int end,
                           @Nullable Paint.FontMetricsInt fm) {
            int s = trimStart(text, start, end);
            int e = trimEnd(text, s, end);
            Paint measure = new Paint(paint);
            configurePaint(measure);
            return Math.round(measure.measureText(text, s, e) + padH * 2f);
        }

        @Override
        public void draw(@NonNull Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, @NonNull Paint paint) {
            int s = trimStart(text, start, end);
            int e = trimEnd(text, s, end);
            Paint p = new Paint(paint);
            configurePaint(p);
            float textWidth = p.measureText(text, s, e);
            Paint.FontMetrics fm = p.getFontMetrics();
            float rectTop = y + fm.ascent - 1.5f;
            float rectBottom = y + fm.descent + 1.5f;
            RectF rect = new RectF(x, rectTop, x + textWidth + padH * 2f, rectBottom);
            p.setColor(bgColor);
            canvas.drawRoundRect(rect, radius, radius, p);
            p.setColor(textColor);
            canvas.drawText(text, s, e, x + padH, y, p);
        }
    }
}
