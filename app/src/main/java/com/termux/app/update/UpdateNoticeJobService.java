package com.termux.app.update;

import android.app.job.JobParameters;
import android.app.job.JobService;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** The daily look for a newer build ({@link UpdateNotice}): a check of a few kilobytes, never a download. */
public final class UpdateNoticeJobService extends JobService {

    @Nullable private UpdateController.Listener listener;

    @Override
    public boolean onStartJob(@NonNull JobParameters params) {
        if (!UpdateNotice.isEnabled(this)) {
            UpdateNotice.clear(this);
            return false;
        }
        UpdateController controller = UpdateController.getInstance(this);
        // Someone is checking or updating by hand, which tells more than a notice
        if (controller.isBusy()) return false;
        listener = (target, state) -> {
            if (target != UpdateTarget.CORE || state.phase == UpdateState.Phase.CHECKING) return;
            stopListening();
            UpdateNotice.onChecked(this, state);
            jobFinished(params, false);
        };
        controller.addListener(listener);
        controller.checkTarget(UpdateTarget.CORE, UpdateChannel.LATEST);
        return true;
    }

    @Override
    public boolean onStopJob(@NonNull JobParameters params) {
        stopListening();
        return false;
    }

    private void stopListening() {
        if (listener != null) UpdateController.getInstance(this).removeListener(listener);
        listener = null;
    }
}
