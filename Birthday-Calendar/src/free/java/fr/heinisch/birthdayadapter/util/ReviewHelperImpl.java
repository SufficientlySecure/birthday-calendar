package fr.heinisch.birthdayadapter.util;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.VisibleForTesting;

import com.google.android.play.core.review.ReviewInfo;
import com.google.android.play.core.review.ReviewManager;
import com.google.android.play.core.review.ReviewManagerFactory;
import com.google.android.gms.tasks.Task;

import java.util.concurrent.TimeUnit;

public class ReviewHelperImpl implements ReviewHelper {

    /** Separate file, so writing it does not trigger the sync preference listener. */
    @VisibleForTesting
    static final String PREFS_NAME = "review_prefs";
    @VisibleForTesting
    static final String PREF_LAST_REQUEST = "last_review_request";
    @VisibleForTesting
    static final long MIN_INTERVAL_MS = TimeUnit.DAYS.toMillis(60);

    @Override
    public void maybeShowReviewDialog(Activity activity) {
        if (activity == null) {
            return;
        }
        SharedPreferences prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (!shouldRequestReview(VersionHelper.isFullVersionUnlocked(activity),
                prefs.getLong(PREF_LAST_REQUEST, 0L), now)) {
            return;
        }
        // Remember the request before starting it: the screen calls this on every scroll to the
        // bottom, and the flow completes asynchronously. The timestamp also survives restarts,
        // so the prompt is not shown again on every app start.
        prefs.edit().putLong(PREF_LAST_REQUEST, now).apply();

        ReviewManager manager = ReviewManagerFactory.create(activity);
        Task<ReviewInfo> request = manager.requestReviewFlow();
        request.addOnCompleteListener(task -> {
            if (task.isSuccessful() && !activity.isFinishing() && !activity.isDestroyed()) {
                ReviewInfo reviewInfo = task.getResult();
                manager.launchReviewFlow(activity, reviewInfo);
            }
        });
    }

    /**
     * Only full-version users are asked, and at most once per {@link #MIN_INTERVAL_MS}.
     */
    @VisibleForTesting
    static boolean shouldRequestReview(boolean fullVersionUnlocked, long lastRequest, long now) {
        if (!fullVersionUnlocked) {
            return false;
        }
        return lastRequest == 0L || now - lastRequest >= MIN_INTERVAL_MS;
    }
}
