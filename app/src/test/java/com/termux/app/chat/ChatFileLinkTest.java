package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;


import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** File paths in an agent's reply are tappable links that reach the file preview. */
@RunWith(RobolectricTestRunner.class)
public class ChatFileLinkTest {
    @Test
    public void aPathInAnAgentReplyIsATappableFileLink() {
        Context c = new android.view.ContextThemeWrapper(org.robolectric.RuntimeEnvironment.getApplication(),
            com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
        List<String> opened = new ArrayList<>();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, opened::add);
        adapter.submitList(Collections.singletonList(new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null,
            "See `/home/me/repo/README.md` for details.", null, null, null, null, null,
            Collections.emptyList())));
        FrameLayout parent = new FrameLayout(c);
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0));
        adapter.onBindViewHolder(holder, 0);

        TextView tv = findLinkText(holder.itemView);
        assertNotNull("no text view with a link", tv);
        assertTrue("links must be tappable: " + tv.getMovementMethod(),
            tv.getMovementMethod() instanceof LinkMovementMethod);
        assertTrue("the text stays selectable", tv.isTextSelectable());
        ClickableSpan[] spans = ((Spanned) tv.getText()).getSpans(0, tv.getText().length(), ClickableSpan.class);
        spans[0].onClick(tv);
        assertEquals(Collections.singletonList("file:///home/me/repo/README.md"), opened);
    }

    private static TextView findLinkText(View v) {
        if (v instanceof TextView && ((TextView) v).getText() instanceof Spanned) {
            Spanned s = (Spanned) ((TextView) v).getText();
            if (s.getSpans(0, s.length(), ClickableSpan.class).length > 0) return (TextView) v;
        }
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                TextView found = findLinkText(((ViewGroup) v).getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }
}
