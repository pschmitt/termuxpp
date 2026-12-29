package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable models for TermuxPP Chat View, matching {@code tpp-chatd}'s {@code /v1/} JSON API. */
public final class ChatModels {
    private ChatModels() { }

    public static final class QuickOption {
        @NonNull public final String label;
        @NonNull public final String action;
        @NonNull public final String value;
        /** The dialog it answers ({@link ApprovalDialog#id}); null when it answers none or the daemon names none. */
        @Nullable public final String dialogId;

        public QuickOption(@NonNull String label, @NonNull String action, @NonNull String value) {
            this(label, action, value, null);
        }

        public QuickOption(@NonNull String label, @NonNull String action, @NonNull String value,
                           @Nullable String dialogId) {
            this.label = label;
            this.action = action;
            this.value = value;
            this.dialogId = dialogId;
        }

        /** Whether it allows what the agent asks for, only this once. */
        public boolean isOneTimeAllow() {
            return ChatQuestionModel.isOneTimeAllow(label);
        }

        /** Whether it refuses what the agent asks for. */
        public boolean isDenial() {
            return ChatQuestionModel.isDeny(label) || ChatQuestionModel.isNo(label);
        }

        @Override
        public boolean equals(@Nullable Object o) {
            if (this == o) return true;
            if (!(o instanceof QuickOption)) return false;
            QuickOption other = (QuickOption) o;
            return label.equals(other.label) && action.equals(other.action) && value.equals(other.value)
                && Objects.equals(dialogId, other.dialogId);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(label, action, value, dialogId);
        }

        @NonNull
        public static List<QuickOption> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<QuickOption> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String label = o.optString("label");
                String action = o.optString("action", "send");
                String value = o.optString("value");
                if (label.isEmpty() || value.isEmpty()) continue;
                list.add(new QuickOption(label, action, value));
            }
            return list;
        }
    }

    /** One numbered option of an approval {@link ApprovalDialog}; answered with the response action {@code option:KEY}. */
    public static final class ApprovalOption {
        @NonNull public final String key;
        @NonNull public final String label;
        public final boolean selected;

        public ApprovalOption(@NonNull String key, @NonNull String label, boolean selected) {
            this.key = key;
            this.label = label;
            this.selected = selected;
        }

        /** A "No, ..." option. */
        public boolean isNegative() {
            return ChatQuestionModel.isNo(label);
        }
    }

    /**
     * The approval or choice dialog the daemon read from the agent's pane ({@code dialog} of the state frame):
     * its question, the command or diff it is about and its numbered options.
     */
    public static final class ApprovalDialog {
        /**
         * Names this very request (newer daemons). Sent back as {@code dialogId} with the answer, which the daemon
         * refuses when another dialog is open by then.
         */
        @Nullable public final String id;
        @Nullable public final String title;
        @NonNull public final String question;
        @NonNull public final List<String> detail;
        @NonNull public final List<ApprovalOption> options;
        /** The question takes several answers (checkboxes); false from daemons that do not say. */
        public final boolean multiSelect;
        /** The structured questions of an {@code AskUserQuestion} (newer daemons); empty otherwise. */
        @NonNull public final List<DialogQuestion> questions;
        /** What the agent itself warns about: Claude could not read the command safely, for one. */
        @Nullable public String warning;
        /** Claude asks before it switches the model or the effort in a conversation it has cached: no tool to allow. */
        boolean modelChange;

        public ApprovalDialog(@Nullable String title, @NonNull String question, @NonNull List<String> detail,
                      @NonNull List<ApprovalOption> options) {
            this(title, question, detail, options, false);
        }

        public ApprovalDialog(@Nullable String title, @NonNull String question, @NonNull List<String> detail,
                      @NonNull List<ApprovalOption> options, boolean multiSelect) {
            this(title, question, detail, options, multiSelect, java.util.Collections.emptyList());
        }

        public ApprovalDialog(@Nullable String title, @NonNull String question, @NonNull List<String> detail,
                      @NonNull List<ApprovalOption> options, boolean multiSelect,
                      @NonNull List<DialogQuestion> questions) {
            this(null, title, question, detail, options, multiSelect, questions);
        }

        public ApprovalDialog(@Nullable String id, @Nullable String title, @NonNull String question,
                      @NonNull List<String> detail, @NonNull List<ApprovalOption> options, boolean multiSelect,
                      @NonNull List<DialogQuestion> questions) {
            this.id = id;
            this.questions = questions;
            this.multiSelect = multiSelect;
            this.title = title;
            this.question = question;
            this.detail = detail;
            this.options = options;
        }

        /**
         * What a change of the dialog shows in a notification: equal for the same request that reads the same. A
         * second request with the same text is another one: its buttons must carry its own {@link #id}.
         */
        @NonNull
        public String signature() {
            StringBuilder sb = new StringBuilder();
            sb.append(id).append('\n').append(title).append('\n').append(question).append('\n').append(detail).append('\n');
            for (ApprovalOption o : options) sb.append(o.key).append('=').append(o.label).append(';');
            for (DialogQuestion q : questions) {
                sb.append('\n').append(q.header).append('|').append(q.question).append('|').append(q.multiSelect);
                for (QuestionOption o : q.options) sb.append('|').append(o.key).append('=').append(o.label);
            }
            if (warning != null) sb.append("\nwarning=").append(warning);
            return sb.toString();
        }

        /** The dialog of a state frame, or null when there is none or it is malformed. */
        @Nullable
        public static ApprovalDialog fromJson(@Nullable JSONObject obj) {
            if (obj == null) return null;
            String question = optNonEmpty(obj, "question");
            JSONArray opts = obj.optJSONArray("options");
            if (question == null || opts == null) return null;
            List<ApprovalOption> options = new ArrayList<>(opts.length());
            for (int i = 0; i < opts.length(); i++) {
                JSONObject o = opts.optJSONObject(i);
                if (o == null) continue;
                String key = o.optString("key");
                String label = o.optString("label");
                if (key.isEmpty() || label.isEmpty()) continue;
                options.add(new ApprovalOption(key, label, o.optBoolean("selected", false)));
            }
            if (options.isEmpty()) return null;
            List<String> detail = new ArrayList<>();
            JSONArray lines = obj.optJSONArray("detail");
            if (lines != null) {
                for (int i = 0; i < lines.length(); i++) detail.add(lines.optString(i, ""));
            }
            List<DialogQuestion> questions = new ArrayList<>();
            JSONArray qs = obj.optJSONArray("questions");
            for (int i = 0; qs != null && i < qs.length(); i++) {
                DialogQuestion q = DialogQuestion.fromJson(qs.optJSONObject(i));
                if (q == null) {
                    // One malformed question: indexes would no longer match the daemon's, so none is used
                    questions.clear();
                    break;
                }
                questions.add(q);
            }
            ApprovalDialog dialog = new ApprovalDialog(optNonEmpty(obj, "id"), optNonEmpty(obj, "title"), question,
                detail, options, obj.optBoolean("multiSelect", false), questions);
            dialog.modelChange = "model-change".equals(obj.optString("kind", ""));
            dialog.warning = optNonEmpty(obj, "warning");
            return dialog;
        }
    }

    /** One question of the dialog's structured {@code questions}: its options carry description and recommendation. */
    public static final class DialogQuestion {
        @NonNull public final String header;
        @NonNull public final String question;
        public final boolean multiSelect;
        @NonNull public final List<QuestionOption> options;

        public DialogQuestion(@NonNull String header, @NonNull String question, boolean multiSelect,
                              @NonNull List<QuestionOption> options) {
            this.header = header;
            this.question = question;
            this.multiSelect = multiSelect;
            this.options = options;
        }

        @Nullable
        static DialogQuestion fromJson(@Nullable JSONObject obj) {
            if (obj == null) return null;
            String question = optNonEmpty(obj, "question");
            JSONArray opts = obj.optJSONArray("options");
            if (question == null || opts == null) return null;
            List<QuestionOption> options = new ArrayList<>(opts.length());
            for (int i = 0; i < opts.length(); i++) {
                JSONObject o = opts.optJSONObject(i);
                String key = o == null ? "" : o.optString("key");
                String label = o == null ? "" : o.optString("label");
                if (key.isEmpty() || label.isEmpty()) return null;
                options.add(new QuestionOption(key, label, o.optString("description", ""),
                    o.optBoolean("recommended", false)));
            }
            if (options.isEmpty()) return null;
            String header = obj.optString("header", "");
            return new DialogQuestion(header, question, obj.optBoolean("multiSelect", false), options);
        }
    }

    /** An option of a {@link DialogQuestion}; the label has no "(Recommended)" suffix. */
    public static final class QuestionOption {
        @NonNull public final String key;
        @NonNull public final String label;
        @NonNull public final String description;
        public final boolean recommended;

        public QuestionOption(@NonNull String key, @NonNull String label, @NonNull String description,
                              boolean recommended) {
            this.key = key;
            this.label = label;
            this.description = description;
            this.recommended = recommended;
        }
    }

    /**
     * How the daemon says a session's agent is drawn: the id of the configured agent (the variant, for example
     * {@code claude-work}), and its label, Nerd Font glyph and {@code #rrggbb} colour when it knows them. Absent
     * on sessions of daemons that predate it.
     */
    public static final class AgentLook {
        @Nullable public final String id;
        @Nullable public final String label;
        /** A Nerd Font glyph; the app draws program icons by kind and keeps this for text. */
        @Nullable public final String icon;
        /** ARGB, or null when the daemon sent none or a malformed one. */
        @Nullable public final Integer color;

        public AgentLook(@Nullable String id, @Nullable String label, @Nullable String icon, @Nullable Integer color) {
            this.id = id;
            this.label = label;
            this.icon = icon;
            this.color = color;
        }

        /** The look in a session object ({@code agentId}, {@code label}, {@code icon}, {@code color}), or null. */
        @Nullable
        public static AgentLook fromJson(@NonNull JSONObject obj) {
            String id = optNonEmpty(obj, "agentId");
            String label = optNonEmpty(obj, "label");
            String icon = optNonEmpty(obj, "icon");
            Integer color = parseColor(optNonEmpty(obj, "color"));
            if (id == null && label == null && icon == null && color == null) return null;
            return new AgentLook(id, label, icon, color);
        }

        /** {@code #rrggbb} (also {@code #aarrggbb}) as opaque ARGB; null for anything else. */
        @Nullable
        public static Integer parseColor(@Nullable String hex) {
            if (hex == null || !hex.startsWith("#") || (hex.length() != 7 && hex.length() != 9)) return null;
            try {
                long value = Long.parseLong(hex.substring(1), 16);
                return hex.length() == 7 ? (int) (0xFF000000L | value) : (int) value;
            } catch (NumberFormatException e) {
                return null;
            }
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof AgentLook)) return false;
            AgentLook other = (AgentLook) o;
            return Objects.equals(id, other.id) && Objects.equals(label, other.label)
                && Objects.equals(icon, other.icon) && Objects.equals(color, other.color);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, label, icon, color);
        }
    }

    /** A background command ({@code shell}), monitor or subagent ({@code agent}) of a session. */
    public static final class Task {
        public static final String RUNNING = "running";

        @NonNull public final String id;
        @NonNull public final String kind;
        @NonNull public final String label;
        @Nullable public final String detail;
        @NonNull public final String status;
        /** Unix milliseconds. */
        public final long startedAt;
        /** Unix milliseconds; 0 while the task runs. */
        public final long endedAt;
        /** The id to read a subagent's transcript with ({@code /tasks/ID/items}), when it can be read. */
        @Nullable public final String transcript;

        public Task(@NonNull String id, @NonNull String kind, @NonNull String label, @Nullable String detail,
                    @NonNull String status, long startedAt, long endedAt, @Nullable String transcript) {
            this.id = id;
            this.kind = kind;
            this.label = label;
            this.detail = detail;
            this.status = status;
            this.startedAt = startedAt;
            this.endedAt = endedAt;
            this.transcript = transcript;
        }

        public boolean isRunning() {
            return RUNNING.equals(status);
        }

        @Nullable
        public static Task fromJson(@Nullable JSONObject o) {
            if (o == null) return null;
            String id = o.optString("id", "");
            if (id.isEmpty()) return null;
            String label = o.optString("label", "");
            return new Task(id, o.optString("kind", "shell"), label.isEmpty() ? id : label,
                optNonEmpty(o, "detail"), o.optString("status", RUNNING),
                o.optLong("startedAt", 0), o.optLong("endedAt", 0), optNonEmpty(o, "transcript"));
        }

        @NonNull
        public static List<Task> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<Task> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                Task t = fromJson(arr.optJSONObject(i));
                if (t != null) list.add(t);
            }
            return list;
        }

        @Override
        public boolean equals(@Nullable Object o) {
            if (!(o instanceof Task)) return false;
            Task t = (Task) o;
            return id.equals(t.id) && kind.equals(t.kind) && label.equals(t.label)
                && Objects.equals(detail, t.detail) && status.equals(t.status) && startedAt == t.startedAt
                && endedAt == t.endedAt && Objects.equals(transcript, t.transcript);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, kind, status, startedAt, endedAt);
        }
    }

    /**
     * A panel of a session: a pane an agent opened next to its own to show something live, typically a log
     * ({@code panels} of a session; absent from older daemons). {@code exitStatus} is null while it runs.
     */
    public static final class Panel {
        public static final String LOG = "log";
        public static final String DIFF = "diff";
        public static final String IMAGE = "image";
        public static final String FILE = "file";
        public static final String PROGRESS = "progress";

        @NonNull public final String paneId;
        @NonNull public final String title;
        public final boolean running;
        @Nullable public final Integer exitStatus;
        /** What the panel shows: {@link #LOG} (also for a daemon that sends no kind), diff, image, file or progress. */
        @NonNull public final String kind;
        /** A diff, image or file panel's source: the diff file, or the path with an optional {@code :line}. */
        @Nullable public final String src;
        /** A progress panel's steps. */
        @Nullable public final PanelProgress progress;

        public Panel(@NonNull String paneId, @NonNull String title, boolean running, @Nullable Integer exitStatus) {
            this(paneId, title, running, exitStatus, LOG, null, null);
        }

        public Panel(@NonNull String paneId, @NonNull String title, boolean running, @Nullable Integer exitStatus,
                     @NonNull String kind, @Nullable String src, @Nullable PanelProgress progress) {
            this.paneId = paneId;
            this.title = title;
            this.running = running;
            this.exitStatus = exitStatus;
            this.kind = kind;
            this.src = src;
            this.progress = progress;
        }

        /** Only a log is a command's output that can run and be stopped. */
        public boolean isLog() {
            return LOG.equals(kind);
        }

        @Nullable
        public static Panel fromJson(@Nullable JSONObject o) {
            if (o == null) return null;
            String paneId = o.optString("paneId", "");
            if (paneId.isEmpty()) return null;
            String title = o.optString("title", "");
            Integer exit = o.isNull("exitStatus") || !o.has("exitStatus") ? null : o.optInt("exitStatus", 0);
            String kind = o.optString("kind", LOG);
            if (!DIFF.equals(kind) && !IMAGE.equals(kind) && !FILE.equals(kind) && !PROGRESS.equals(kind)) {
                kind = LOG;
            }
            String src = o.isNull("src") ? null : o.optString("src", null);
            return new Panel(paneId, title.isEmpty() ? paneId : title, o.optBoolean("running", exit == null), exit,
                kind, src == null || src.isEmpty() ? null : src, PanelProgress.fromJson(o.optJSONObject("progress")));
        }

        @NonNull
        public static List<Panel> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<Panel> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                Panel p = fromJson(arr.optJSONObject(i));
                if (p != null) list.add(p);
            }
            return list;
        }

        @Override
        public boolean equals(@Nullable Object o) {
            if (!(o instanceof Panel)) return false;
            Panel p = (Panel) o;
            return paneId.equals(p.paneId) && title.equals(p.title) && running == p.running
                && Objects.equals(exitStatus, p.exitStatus) && kind.equals(p.kind) && Objects.equals(src, p.src)
                && Objects.equals(progress, p.progress);
        }

        @Override
        public int hashCode() {
            return Objects.hash(paneId, title, running, exitStatus, kind, src, progress);
        }
    }

    /**
     * The steps of a progress panel ({@code progress} of a panel): each with the Unix seconds it started and
     * ended, and the index of the running one. Time left is estimated from the finished steps; there is no
     * percentage, the count of finished steps ("3/4") is the measure.
     */
    public static final class PanelProgress {
        public static final class Step {
            @NonNull public final String label;
            /** Unix seconds; 0 while pending. */
            public final long startedAt;
            /** Unix seconds; 0 until finished. */
            public final long endedAt;

            public Step(@NonNull String label, long startedAt, long endedAt) {
                this.label = label;
                this.startedAt = startedAt;
                this.endedAt = endedAt;
            }

            public boolean finished() {
                return endedAt > 0;
            }

            @Override public boolean equals(@Nullable Object o) {
                if (!(o instanceof Step)) return false;
                Step s = (Step) o;
                return label.equals(s.label) && startedAt == s.startedAt && endedAt == s.endedAt;
            }

            @Override public int hashCode() {
                return Objects.hash(label, startedAt, endedAt);
            }
        }

        @NonNull public final List<Step> steps;
        /** Index of the running step, -1 when all are done. */
        public final int current;

        public PanelProgress(@NonNull List<Step> steps, int current) {
            this.steps = steps;
            this.current = current;
        }

        @Nullable
        public static PanelProgress fromJson(@Nullable JSONObject o) {
            if (o == null) return null;
            JSONArray arr = o.optJSONArray("steps");
            if (arr == null) return null;
            List<Step> steps = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject s = arr.optJSONObject(i);
                if (s == null) continue;
                steps.add(new Step(s.optString("label", ""), s.optLong("startedAt", 0), s.optLong("endedAt", 0)));
            }
            int current = o.isNull("current") ? -1 : o.optInt("current", -1);
            return new PanelProgress(steps, current >= steps.size() ? -1 : current);
        }

        public int finishedCount() {
            int n = 0;
            for (Step s : steps) if (s.finished()) n++;
            return n;
        }

        /** The fraction of finished steps, for the ring. */
        public float fraction() {
            return steps.isEmpty() ? 0f : finishedCount() / (float) steps.size();
        }

        /** Seconds left, from the average duration of the finished steps; -1 while none has finished or all are. */
        public long etaSeconds(long nowSeconds) {
            if (current < 0) return -1;
            long total = 0;
            int done = 0;
            for (Step s : steps) {
                if (s.finished() && s.startedAt > 0) {
                    total += Math.max(0, s.endedAt - s.startedAt);
                    done++;
                }
            }
            if (done == 0) return -1;
            long avg = total / done;
            long elapsed = steps.get(current).startedAt > 0 ? Math.max(0, nowSeconds - steps.get(current).startedAt) : 0;
            return Math.max(0, avg - elapsed) + avg * (steps.size() - current - 1);
        }

        @Override public boolean equals(@Nullable Object o) {
            if (!(o instanceof PanelProgress)) return false;
            PanelProgress p = (PanelProgress) o;
            return current == p.current && steps.equals(p.steps);
        }

        @Override public int hashCode() {
            return Objects.hash(steps, current);
        }
    }

    /** A Claude artifact a conversation created or updated ({@code artifacts} of a session; absent from older daemons). */
    public static final class Artifact {
        @NonNull public final String url;
        @NonNull public final String title;
        @NonNull public final String slug;
        /** The artifact type's title ({@code Design}), when known. */
        @Nullable public final String kind;
        /** Unix milliseconds of the latest create or update. */
        public final long updatedAt;
        /** Whether the conversation created it (else it updated it). */
        public final boolean created;

        public Artifact(@NonNull String url, @NonNull String title, @NonNull String slug, @Nullable String kind,
                        long updatedAt, boolean created) {
            this.url = url;
            this.title = title;
            this.slug = slug;
            this.kind = kind;
            this.updatedAt = updatedAt;
            this.created = created;
        }

        @Nullable
        public static Artifact fromJson(@Nullable JSONObject o) {
            if (o == null) return null;
            String url = o.optString("url", "");
            if (url.isEmpty()) return null;
            String slug = o.optString("slug", "");
            String title = o.optString("title", "");
            return new Artifact(url, title.isEmpty() ? "Artifact" : title, slug.isEmpty() ? url : slug,
                optNonEmpty(o, "kind"), o.optLong("updatedAt", 0), o.optBoolean("created", false));
        }

        @NonNull
        public static List<Artifact> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<Artifact> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                Artifact a = fromJson(arr.optJSONObject(i));
                if (a != null) list.add(a);
            }
            return list;
        }

        @Override
        public boolean equals(@Nullable Object o) {
            if (!(o instanceof Artifact)) return false;
            Artifact a = (Artifact) o;
            return url.equals(a.url) && title.equals(a.title) && slug.equals(a.slug)
                && Objects.equals(kind, a.kind) && updatedAt == a.updatedAt && created == a.created;
        }

        @Override
        public int hashCode() {
            return Objects.hash(url, title, updatedAt);
        }
    }

    /** A model a host's agent entry offers ({@code models} of {@code /v1/agents}). */
    public static final class ModelOption {
        @NonNull public final String id;
        @NonNull public final String label;
        /** The id an alias ({@code opus}) stands for, when the daemon says. */
        @Nullable public final String resolved;
        /** The reasoning efforts it takes, the least first; empty when it has none or from an older daemon. */
        @NonNull public final List<String> efforts;

        public ModelOption(@NonNull String id, @NonNull String label) {
            this(id, label, null, Collections.emptyList());
        }

        ModelOption(@NonNull String id, @NonNull String label, @Nullable String resolved,
                    @NonNull List<String> efforts) {
            this.id = id;
            this.label = label;
            this.resolved = resolved;
            this.efforts = efforts;
        }

        @NonNull
        public static List<ModelOption> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<ModelOption> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "").trim();
                if (id.isEmpty()) continue;
                String label = o.optString("label", "").trim();
                JSONArray levels = o.optJSONArray("efforts");
                List<String> efforts = new ArrayList<>();
                for (int n = 0; levels != null && n < levels.length(); n++) {
                    String level = levels.optString(n, "").trim();
                    if (!level.isEmpty()) efforts.add(level);
                }
                list.add(new ModelOption(id, label.isEmpty() ? id : label, optNonEmpty(o, "resolved"), efforts));
            }
            return list;
        }
    }

    /** A usage limit the agent hit ({@code limitHit} of a session): present while it holds. */
    public static final class LimitHit {
        /** Unix milliseconds the daemon saw it. */
        public final long sinceMs;
        /** Unix milliseconds the window resets at; 0 when unknown. */
        public final long resetsAtMs;
        /** The agent's own words, when it sent some. */
        @Nullable public final String detail;
        /** {@code stale} or {@code disabled}: Claude will not resume by itself; null otherwise. */
        @Nullable public final String autoResume;

        public LimitHit(long sinceMs, long resetsAtMs, @Nullable String detail, @Nullable String autoResume) {
            this.sinceMs = sinceMs;
            this.resetsAtMs = resetsAtMs;
            this.detail = detail;
            this.autoResume = autoResume;
        }

        /** Seconds on the wire; null for an absent or malformed value. */
        @Nullable
        public static LimitHit fromJson(@Nullable JSONObject o) {
            if (o == null) return null;
            return new LimitHit(secondsToMs(o.optLong("since", 0)), secondsToMs(o.optLong("resetsAt", 0)),
                optNonEmpty(o, "detail"), optNonEmpty(o, "autoResume"));
        }

        private static long secondsToMs(long v) {
            if (v <= 0) return 0;
            return v < 100_000_000_000L ? v * 1000 : v;
        }

        @Override
        public boolean equals(@Nullable Object o) {
            if (!(o instanceof LimitHit)) return false;
            LimitHit l = (LimitHit) o;
            return sinceMs == l.sinceMs && resetsAtMs == l.resetsAtMs && Objects.equals(detail, l.detail)
                && Objects.equals(autoResume, l.autoResume);
        }

        @Override
        public int hashCode() {
            return Objects.hash(sinceMs, resetsAtMs);
        }
    }

    /** What the daemon says about the session's context window and cost ({@code tokens}); every part may be absent. */
    public static final class Tokens {
        /** Share of the context window in use, 0 to 100; -1 when unknown. */
        public final int contextPercent;
        /** What the session cost so far in US dollars; negative when unknown. */
        public final double cost;
        /** Tokens used by the whole session; 0 when unknown. */
        public final long total;
        /** Tokens in the context now; 0 when unknown (agy gives this without a window size). */
        public final long context;

        public Tokens(int contextPercent, double cost, long total) {
            this(contextPercent, cost, total, 0);
        }

        public Tokens(int contextPercent, double cost, long total, long context) {
            this.contextPercent = contextPercent;
            this.cost = cost;
            this.total = total;
            this.context = context;
        }

        @Nullable
        public static Tokens fromJson(@Nullable JSONObject o) {
            if (o == null) return null;
            int percent = o.has("contextPercent") ? o.optInt("contextPercent", -1) : -1;
            double cost = o.has("cost") ? o.optDouble("cost", -1) : -1;
            if (Double.isNaN(cost)) cost = -1;
            long total = o.optLong("total", 0);
            long context = o.optLong("context", 0);
            if (percent < 0 && cost < 0 && total <= 0 && context <= 0) return null;
            return new Tokens(Math.min(percent, 100), cost, total, Math.max(context, 0));
        }

        @Override
        public boolean equals(@Nullable Object o) {
            if (!(o instanceof Tokens)) return false;
            Tokens t = (Tokens) o;
            return contextPercent == t.contextPercent && Double.compare(cost, t.cost) == 0 && total == t.total
                && context == t.context;
        }

        @Override
        public int hashCode() {
            return Objects.hash(contextPercent, cost, total);
        }
    }

    public static final class Session {
        @NonNull public final String id;
        @NonNull public final String agent;
        @NonNull public final String tmuxSession;
        @NonNull public final String windowId;
        public final int windowIndex;
        @NonNull public final String windowName;
        @NonNull public final String paneId;
        @NonNull public final String cwd;
        /** The tmux session's name; empty from older daemons ({@link #tmuxSession} may be its id). */
        @NonNull public String tmuxSessionName = "";
        @Nullable public final String state;
        @Nullable public final String prompt;
        @Nullable public final String title;
        @Nullable public final String lastSnippet;
        @NonNull public final List<QuickOption> options;
        @Nullable public final String host;
        @Nullable public final String endpointUrl;
        /** The daemon's agent variant, label and colour; set once by {@link #fromJson}, null from older daemons. */
        @Nullable public AgentLook look;
        /** The model the agent last answered with, as the daemon names it; null from older daemons or while unknown. */
        @Nullable public String model;
        /** Claude's permission mode ({@code default}, {@code acceptEdits}, {@code plan}, {@code bypassPermissions}, {@code auto}); null for other agents or while unknown. */
        @Nullable public String permissionMode;
        /** The reasoning effort ({@code high}, {@code xhigh}, an OpenCode variant), as the agent reports it; null while unknown. */
        @Nullable public String effort;
        /** OpenCode's selected agent ({@code build}, {@code plan}); null for the others. */
        @Nullable public String agentName;
        /** Prompts waiting in the agent's queue ({@code queueSize}); 0 when none or unknown. */
        public int queueSize;
        /** The usage limit the agent hit and that still holds; null otherwise. */
        @Nullable public LimitHit limitHit;
        /** Context share and cost; null while the daemon does not know either. */
        @Nullable public Tokens tokens;
        /** Claude's hook setup: {@code active}, {@code missing} or {@code unknown}; null from older daemons and other agents. */
        @Nullable public String hooks;
        /** Background commands, monitors and subagents of the session; empty from older daemons. */
        @NonNull public List<Task> tasks = Collections.emptyList();
        /** Claude artifacts the conversation created or updated; empty from older daemons and other agents. */
        @NonNull public List<Artifact> artifacts = Collections.emptyList();
        /** Panels the agent opened (logs it follows); empty from older daemons and when there are none. */
        @NonNull public List<Panel> panels = Collections.emptyList();
        /** Unix milliseconds the session has been in {@link #state} since, per the daemon's {@code since}; 0 if unknown. */
        public long stateSinceMs;
        /** The approval or question dialog open while the session waits; null from older daemons and when none is open. */
        @Nullable public ApprovalDialog dialog;
        /** The user pinned the conversation: it is at the top of the list. */
        public boolean pinned;
        /** Its place in the user's own order of the list, which the web UI sets by dragging; null without one. */
        @Nullable public Long rank;
        /** {@link #title} is a name the user gave it, not the agent's own. */
        public boolean renamed;
        /** How far its move to another host is; null while it does not move, and from older daemons. */
        @Nullable public ChatMoving moving;

        public Session(@NonNull String id, @NonNull String agent, @NonNull String tmuxSession,
                       @NonNull String windowId, int windowIndex, @NonNull String windowName,
                       @NonNull String paneId, @NonNull String cwd,
                       @Nullable String state, @Nullable String prompt) {
            this(id, agent, tmuxSession, windowId, windowIndex, windowName, paneId, cwd, state, prompt,
                null, null, Collections.emptyList(), null, null);
        }

        public Session(@NonNull String id, @NonNull String agent, @NonNull String tmuxSession,
                       @NonNull String windowId, int windowIndex, @NonNull String windowName,
                       @NonNull String paneId, @NonNull String cwd,
                       @Nullable String state, @Nullable String prompt,
                       @Nullable String title, @Nullable String lastSnippet,
                       @NonNull List<QuickOption> options) {
            this(id, agent, tmuxSession, windowId, windowIndex, windowName, paneId, cwd, state, prompt,
                title, lastSnippet, options, null, null);
        }

        public Session(@NonNull String id, @NonNull String agent, @NonNull String tmuxSession,
                       @NonNull String windowId, int windowIndex, @NonNull String windowName,
                       @NonNull String paneId, @NonNull String cwd,
                       @Nullable String state, @Nullable String prompt,
                       @Nullable String title, @Nullable String lastSnippet,
                       @NonNull List<QuickOption> options,
                       @Nullable String host, @Nullable String endpointUrl) {
            this.id = id;
            this.agent = agent;
            this.tmuxSession = tmuxSession;
            this.windowId = windowId;
            this.windowIndex = windowIndex;
            this.windowName = windowName;
            this.paneId = paneId;
            this.cwd = cwd;
            this.state = state;
            this.prompt = prompt;
            this.title = title;
            this.lastSnippet = lastSnippet;
            this.options = options;
            this.host = host;
            this.endpointUrl = endpointUrl;
        }

        @NonNull
        public Session withEndpoint(@Nullable String host, @Nullable String endpointUrl) {
            Session copy = new Session(id, agent, tmuxSession, windowId, windowIndex, windowName, paneId, cwd,
                state, prompt, title, lastSnippet, options, host, endpointUrl);
            copyFactsTo(copy);
            return copy;
        }

        /** The same session in another place of its tmux session's window list. */
        @NonNull
        public Session withWindowIndex(int newIndex) {
            Session copy = new Session(id, agent, tmuxSession, windowId, newIndex, windowName, paneId, cwd,
                state, prompt, title, lastSnippet, options, host, endpointUrl);
            copyFactsTo(copy);
            return copy;
        }

        /** The same session under another id: the daemon replaced the id of the pane's session. */
        @NonNull
        public Session withId(@NonNull String newId) {
            Session copy = new Session(newId, agent, tmuxSession, windowId, windowIndex, windowName, paneId, cwd,
                state, prompt, title, lastSnippet, options, host, endpointUrl);
            copyFactsTo(copy);
            return copy;
        }

        private void copyFactsTo(@NonNull Session copy) {
            copy.tmuxSessionName = tmuxSessionName;
            copy.look = look;
            copy.model = model;
            copy.permissionMode = permissionMode;
            copy.effort = effort;
            copy.agentName = agentName;
            copy.queueSize = queueSize;
            copy.limitHit = limitHit;
            copy.tokens = tokens;
            copy.hooks = hooks;
            copy.tasks = tasks;
            copy.artifacts = artifacts;
            copy.panels = panels;
            copy.stateSinceMs = stateSinceMs;
            copy.dialog = dialog;
            copy.pinned = pinned;
            copy.rank = rank;
            copy.renamed = renamed;
            copy.moving = moving;
        }

        /** Whether what the agent asks can be answered here: not once its move to another host has begun. */
        public boolean takesAnswers() {
            return moving == null || moving.takesAnswers();
        }

        /** The daemon's {@code since} (Unix seconds, or milliseconds) as milliseconds; 0 when absent. */
        static long sinceMs(@NonNull JSONObject obj) {
            long v = obj.optLong("since", 0);
            if (v <= 0) return 0;
            return v < 100_000_000_000L ? v * 1000 : v;
        }

        /** The configured agent's label ({@code Claude Work}) when the daemon sent one, else the agent name. */
        @NonNull
        public String agentLabel() {
            return look != null && look.label != null ? look.label : agent;
        }

        /**
         * What the app calls the conversation: its topic when the daemon knows it, since several agents can share
         * a tmux window, else the window's name, else the agent.
         */
        @NonNull
        public String displayName() {
            String topic = title == null ? "" : title.trim().replaceAll("\\s+", " ");
            if (!topic.isEmpty()) return topic;
            return !windowName.isEmpty() ? windowName : agentLabel();
        }

        /** The configured agent's id ({@code claude-work}) when the daemon sent one, else the agent name. */
        @NonNull
        public String agentVariant() {
            return look != null && look.id != null ? look.id : agent;
        }

        /** The configured agent's colour (ARGB), or null to use the app's own for the agent. */
        @Nullable
        public Integer agentColor() {
            return look != null ? look.color : null;
        }

        @NonNull
        public static Session fromJson(@NonNull JSONObject obj) throws JSONException {
            Session session = new Session(
                obj.getString("id"),
                obj.optString("agent", "claude"),
                obj.optString("tmuxSession", ""),
                obj.optString("windowId", ""),
                obj.optInt("windowIndex", 0),
                obj.optString("windowName", ""),
                obj.optString("paneId", ""),
                obj.optString("cwd", ""),
                optNonEmpty(obj, "state"),
                optNonEmpty(obj, "prompt"),
                optNonEmpty(obj, "title"),
                optNonEmpty(obj, "lastSnippet"),
                QuickOption.listFromJson(obj.optJSONArray("options"))
            );
            session.tmuxSessionName = obj.optString("tmuxSessionName", "");
            session.look = AgentLook.fromJson(obj);
            session.model = optNonEmpty(obj, "model");
            session.permissionMode = optNonEmpty(obj, "permissionMode");
            session.effort = optNonEmpty(obj, "effort");
            session.agentName = optNonEmpty(obj, "agentName");
            session.queueSize = Math.max(0, obj.optInt("queueSize", 0));
            session.limitHit = LimitHit.fromJson(obj.optJSONObject("limitHit"));
            session.tokens = Tokens.fromJson(obj.optJSONObject("tokens"));
            session.hooks = optNonEmpty(obj, "hooks");
            session.moving = ChatMoving.fromJson(obj.optJSONObject("moving"));
            session.tasks = Task.listFromJson(obj.optJSONArray("tasks"));
            session.artifacts = Artifact.listFromJson(obj.optJSONArray("artifacts"));
            session.panels = Panel.listFromJson(obj.optJSONArray("panels"));
            session.stateSinceMs = sinceMs(obj);
            session.dialog = ApprovalDialog.fromJson(obj.optJSONObject("dialog"));
            session.pinned = obj.optBoolean("pinned", false);
            session.rank = obj.has("rank") && !obj.isNull("rank") ? obj.optLong("rank") : null;
            session.renamed = obj.optBoolean("renamed", false);
            return session;
        }
    }

    public static final class ImageRef {
        @NonNull public final String id;
        @NonNull public final String url;
        @NonNull public final String mimeType;
        @Nullable public final String alt;

        public ImageRef(@NonNull String id, @NonNull String url, @NonNull String mimeType, @Nullable String alt) {
            this.id = id;
            this.url = url;
            this.mimeType = mimeType;
            this.alt = alt;
        }

        @NonNull
        public static List<ImageRef> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<ImageRef> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id");
                String url = o.optString("url");
                if (id.isEmpty() || url.isEmpty()) continue;
                list.add(new ImageRef(id, url, o.optString("mimeType", "image/png"), optNonEmpty(o, "alt")));
            }
            return list;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof ImageRef)) return false;
            ImageRef other = (ImageRef) o;
            return id.equals(other.id) && url.equals(other.url);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, url);
        }
    }

    /** An {@code [Image #N]} chip of a prompt and the image the daemon resolved it to, when it did. */
    public static final class ImageChip {
        @NonNull public final String marker;
        @Nullable public final String imageId;

        public ImageChip(@NonNull String marker, @Nullable String imageId) {
            this.marker = marker;
            this.imageId = imageId;
        }

        /** Older daemons send none: the list is empty and the chips have no thumbnail. */
        @NonNull
        public static List<ImageChip> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<ImageChip> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String marker = o.optString("marker", "");
                if (marker.isEmpty()) continue;
                list.add(new ImageChip(marker, optNonEmpty(o, "image")));
            }
            return list;
        }

        /** The resolved chips by marker. */
        @NonNull
        public static Map<String, String> imagesByMarker(@NonNull List<ImageChip> chips) {
            if (chips.isEmpty()) return Collections.emptyMap();
            Map<String, String> map = new HashMap<>();
            for (ImageChip chip : chips) {
                if (chip.imageId != null) map.put(chip.marker, chip.imageId);
            }
            return map;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof ImageChip)) return false;
            ImageChip other = (ImageChip) o;
            return marker.equals(other.marker) && Objects.equals(imageId, other.imageId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(marker, imageId);
        }
    }

    public enum Kind { USER, ASSISTANT, THINKING, TOOL_CALL, DIFF, SYSTEM, SHELL }

    /** The {@code status} of the system item that marks a compaction of the conversation (drawn as a divider). */
    public static final String COMPACTED = "compacted";

    public static final class Item {
        @NonNull public final String id;
        @NonNull public final Kind kind;
        @Nullable public final String timestamp;
        @NonNull public final String text;
        @Nullable public final String name;
        @Nullable public final String summary;
        @Nullable public final String input;
        @Nullable public final String output;
        @Nullable public final String status;
        @NonNull public final List<ImageRef> images;
        /** The {@code [Image #N]} chips of {@link #text} (user messages). */
        @NonNull public final List<ImageChip> chips;
        /** Of an agent error (a system item with status {@code error} or {@code retrying}): the agent's own
         *  classification, such as {@code server_error} or {@code rate_limit}. */
        @Nullable public final String errorCode;
        /** Of an agent error: the HTTP status of the provider's answer, 0 when unknown. */
        public final int httpStatus;
        /** The input, output or diff is only a preview; {@link ChatClient#fetchItem} has the whole. */
        public final boolean shortened;
        /** Of a diff: its lines, counted over the whole change. */
        public final int added;
        public final int removed;

        public Item(@NonNull String id, @NonNull Kind kind, @Nullable String timestamp, @NonNull String text,
                    @Nullable String name, @Nullable String summary, @Nullable String input,
                    @Nullable String output, @Nullable String status, @NonNull List<ImageRef> images) {
            this(id, kind, timestamp, text, name, summary, input, output, status, images,
                Collections.emptyList());
        }

        public Item(@NonNull String id, @NonNull Kind kind, @Nullable String timestamp, @NonNull String text,
                    @Nullable String name, @Nullable String summary, @Nullable String input,
                    @Nullable String output, @Nullable String status, @NonNull List<ImageRef> images,
                    @NonNull List<ImageChip> chips) {
            this(id, kind, timestamp, text, name, summary, input, output, status, images, chips, null, 0);
        }

        public Item(@NonNull String id, @NonNull Kind kind, @Nullable String timestamp, @NonNull String text,
                    @Nullable String name, @Nullable String summary, @Nullable String input,
                    @Nullable String output, @Nullable String status, @NonNull List<ImageRef> images,
                    @NonNull List<ImageChip> chips, @Nullable String errorCode, int httpStatus) {
            this(id, kind, timestamp, text, name, summary, input, output, status, images, chips, errorCode,
                httpStatus, false, 0, 0);
        }

        private Item(@NonNull String id, @NonNull Kind kind, @Nullable String timestamp, @NonNull String text,
                     @Nullable String name, @Nullable String summary, @Nullable String input,
                     @Nullable String output, @Nullable String status, @NonNull List<ImageRef> images,
                     @NonNull List<ImageChip> chips, @Nullable String errorCode, int httpStatus, boolean shortened,
                     int added, int removed) {
            this.added = added;
            this.removed = removed;
            this.shortened = shortened;
            this.id = id;
            this.kind = kind;
            this.timestamp = timestamp;
            this.text = text;
            this.name = name;
            this.summary = summary;
            this.input = input;
            this.output = output;
            this.status = status;
            this.images = images;
            this.chips = chips;
            this.errorCode = errorCode;
            this.httpStatus = httpStatus;
        }

        @NonNull
        private Item asShortened(boolean isShortened) {
            return isShortened ? new Item(id, kind, timestamp, text, name, summary, input, output, status, images,
                chips, errorCode, httpStatus, true, added, removed) : this;
        }

        @NonNull
        Item withLines(int added, int removed) {
            return new Item(id, kind, timestamp, text, name, summary, input, output, status, images, chips, errorCode,
                httpStatus, shortened, added, removed);
        }

        /** An agent error or retry notice: a system item with status {@code error} or {@code retrying}. */
        public boolean isAgentError() {
            return kind == Kind.SYSTEM && ("error".equals(status) || "retrying".equals(status));
        }

        @Nullable
        public static Item fromJson(@NonNull JSONObject obj) {
            String id = obj.optString("id");
            String kindStr = obj.optString("kind");
            if (id.isEmpty() || kindStr.isEmpty()) return null;
            String ts = optNonEmpty(obj, "timestamp");
            List<ImageRef> images = ImageRef.listFromJson(obj.optJSONArray("images"));
            switch (kindStr) {
                case "user":
                    return new Item(id, Kind.USER, ts, obj.optString("text", ""),
                        null, null, null, null, null, images,
                        ImageChip.listFromJson(obj.optJSONArray("chips")));
                case "assistant":
                    return new Item(id, Kind.ASSISTANT, ts, obj.optString("markdown", ""),
                        null, null, null, null, null, images);
                case "thinking":
                    return new Item(id, Kind.THINKING, ts, obj.optString("text", ""),
                        null, null, null, null, null, Collections.emptyList());
                case "tool_call":
                    return new Item(id, Kind.TOOL_CALL, ts, "",
                        obj.optString("name", "tool"),
                        obj.optString("summary", obj.optString("name", "tool")),
                        optNonEmpty(obj, "input"),
                        optNonEmpty(obj, "output"),
                        obj.optString("status", "running"),
                        images).asShortened(obj.optBoolean("inputTruncated") || obj.optBoolean("outputTruncated"));
                case "diff":
                    return new Item(id, Kind.DIFF, ts, obj.optString("diff", ""),
                        obj.optString("path", "file"),
                        obj.optString("path", "file"),
                        null, null,
                        obj.optString("status", "ok"),
                        Collections.emptyList()).asShortened(obj.optBoolean("diffTruncated"))
                        .withLines(obj.optInt("added"), obj.optInt("removed"));
                case "shell":
                    // A `!` command the user ran: text is the command
                    return new Item(id, Kind.SHELL, ts, obj.optString("command", ""),
                        null, null, null,
                        optNonEmpty(obj, "output"),
                        obj.optString("status", "running"),
                        Collections.emptyList()).asShortened(obj.optBoolean("outputTruncated"));
                case "system":
                    // A background task's notice carries ok / stopped / failed
                    // An agent's API error carries error / retrying, with its code and HTTP status
                    return new Item(id, Kind.SYSTEM, ts, obj.optString("text", ""),
                        null, null, null, null, optNonEmpty(obj, "status"), Collections.emptyList(),
                        Collections.emptyList(), optNonEmpty(obj, "code"), obj.optInt("httpStatus", 0));
                default:
                    return null;
            }
        }

        @NonNull
        public static List<Item> listFromJson(@Nullable JSONArray arr) {
            List<Item> items = new ArrayList<>();
            if (arr == null) return items;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                Item item = o != null ? fromJson(o) : null;
                if (item != null) items.add(item);
            }
            return items;
        }

        public boolean contentEquals(@NonNull Item other) {
            return id.equals(other.id)
                && kind == other.kind
                && text.equals(other.text)
                && Objects.equals(summary, other.summary)
                && Objects.equals(output, other.output)
                && shortened == other.shortened
                && added == other.added
                && removed == other.removed
                && Objects.equals(status, other.status)
                && images.equals(other.images)
                && chips.equals(other.chips)
                && Objects.equals(errorCode, other.errorCode)
                && httpStatus == other.httpStatus;
        }
    }

    public static final class PendingAttachment {
        @NonNull public final String label;
        @Nullable public final String mimeType;
        @Nullable public final String imageUrl;

        public PendingAttachment(@NonNull String label, @Nullable String mimeType, @Nullable String imageUrl) {
            this.label = label;
            this.mimeType = mimeType;
            this.imageUrl = imageUrl;
        }

        @NonNull
        public static List<PendingAttachment> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<PendingAttachment> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String label = o.optString("label", "");
                if (label.isEmpty()) continue;
                list.add(new PendingAttachment(label, optNonEmpty(o, "mimeType"), optNonEmpty(o, "imageUrl")));
            }
            return list;
        }
    }

    public static final class MessagesPage {
        @NonNull public final Session session;
        @NonNull public final List<Item> items;
        @Nullable public final Integer nextCursor;
        public final long byteOffset;
        @Nullable public final String pendingPrompt;
        @NonNull public final List<PendingAttachment> pendingAttachments;
        /** The chips of {@link #pendingPrompt}. */
        @NonNull public final List<ImageChip> pendingChips;

        public MessagesPage(@NonNull Session session, @NonNull List<Item> items,
                            @Nullable Integer nextCursor, long byteOffset,
                            @Nullable String pendingPrompt,
                            @NonNull List<PendingAttachment> pendingAttachments) {
            this(session, items, nextCursor, byteOffset, pendingPrompt, pendingAttachments,
                Collections.emptyList());
        }

        public MessagesPage(@NonNull Session session, @NonNull List<Item> items,
                            @Nullable Integer nextCursor, long byteOffset,
                            @Nullable String pendingPrompt,
                            @NonNull List<PendingAttachment> pendingAttachments,
                            @NonNull List<ImageChip> pendingChips) {
            this.session = session;
            this.items = items;
            this.nextCursor = nextCursor;
            this.byteOffset = byteOffset;
            this.pendingPrompt = pendingPrompt;
            this.pendingAttachments = pendingAttachments;
            this.pendingChips = pendingChips;
        }
    }

    @Nullable
    private static String optNonEmpty(@NonNull JSONObject obj, @NonNull String key) {
        if (obj.isNull(key)) return null;
        String value = obj.optString(key, "");
        return value.isEmpty() ? null : value;
    }
}
