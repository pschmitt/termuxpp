package com.termux.app.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;

import com.termux.app.activities.SettingsActivity;
import com.termux.app.settings.SettingsSearchIndex;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class UpdateNoticeTest {
    private final Context context = RuntimeEnvironment.getApplication();
    private final NotificationManager manager = context.getSystemService(NotificationManager.class);

    private static UpdateState available(char commit) {
        return UpdateState.of(UpdateState.Phase.AVAILABLE, new UpdateChecker.Offer(
            new String(new char[40]).replace('\0', commit), new UpdateChecker.Asset("a.apk", 70_000_000),
            new UpdateChecker.Asset("SHA256SUMS", 100)));
    }

    private Notification shown() {
        return shadowOf(manager).getNotification(UpdateNotice.NOTIFICATION_ID);
    }

    @Test
    public void oneNoticePerBuild() {
        UpdateNotice.onChecked(context, available('a'));
        assertTrue(String.valueOf(shown().extras.getCharSequence(Notification.EXTRA_TEXT)).contains("aaaaaaa"));
        assertTrue(UpdateNotice.isPending(context));
        manager.cancel(UpdateNotice.NOTIFICATION_ID);
        UpdateNotice.onChecked(context, available('a'));
        assertNull("Dismissed for this build", shown());
        UpdateNotice.onChecked(context, available('b'));
        assertNotNull(shown());
        UpdateNotice.onChecked(context, UpdateState.of(UpdateState.Phase.CHECK_FAILED, null));
        assertNotNull("A failed check says nothing", shown());
        UpdateNotice.onChecked(context, UpdateState.of(UpdateState.Phase.UP_TO_DATE, null));
        assertNull(shown());
        assertFalse(UpdateNotice.isPending(context));
    }

    @Test
    public void theNoticeOpensTheUpdatesScreen() {
        UpdateNotice.onChecked(context, available('a'));
        String id = shadowOf(shown().contentIntent).getSavedIntent()
            .getStringExtra(SettingsActivity.EXTRA_OPEN_SETTING);
        assertEquals(UpdateNotice.SCREEN, id);
        assertTrue(SettingsSearchIndex.build(context).stream().anyMatch(r -> r.id().equals(id)));
    }

    @Test
    public void checksOnceADayAndIsScheduledOnce() {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        scheduler.cancelAll();
        UpdateNotice.onAppStart(context);
        JobInfo job = scheduler.getAllPendingJobs().get(0);
        assertEquals(24 * 60 * 60 * 1000L, job.getIntervalMillis());
        assertTrue(job.isPersisted());
        UpdateNotice.onAppStart(context);
        assertEquals(1, scheduler.getAllPendingJobs().size());
    }
}
