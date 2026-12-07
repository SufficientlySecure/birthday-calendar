package fr.heinisch.birthdayadapter.util;

import static fr.heinisch.birthdayadapter.util.VersionHelper.isFullVersionUnlocked;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.VisibleForTesting;

import com.google.android.gms.tasks.Task;
import com.google.android.play.core.review.ReviewInfo;
import com.google.android.play.core.review.ReviewManager;
import com.google.android.play.core.review.ReviewManagerFactory;

import java.util.concurrent.TimeUnit;

public class ReviewHelperImpl implements ReviewHelper {

    /** Separate file, so writing it does not trigger the sync preference listener. */
    @VisibleForTesting
    static final String PREFS_NAME = "review_prefs";
    @VisibleForTesting
    static final String PREF_LAST_REVIEW_REQUEST = "last_review_request";
    @VisibleForTesting
    static final long MIN_INTERVAL_MS = TimeUnit.DAYS.toMillis(30);

    private boolean isRequesting = false;

    @Override
    public void maybeShowReviewDialog(Activity activity) {
        if (activity == null || isRequesting) {
            return;
        }
        SharedPreferences prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (!shouldRequestReview(isFullVersionUnlocked(activity),
                prefs.getLong(PREF_LAST_REVIEW_REQUEST, 0L), now)) {
            return;
        }

        isRequesting = true;
        ReviewManager manager = ReviewManagerFactory.create(activity);
        Task<ReviewInfo> request = manager.requestReviewFlow();
        request.addOnCompleteListener(task -> {
            isRequesting = false;
            if (task.isSuccessful()) {
                prefs.edit().putLong(PREF_LAST_REVIEW_REQUEST, System.currentTimeMillis()).apply();
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    ReviewInfo reviewInfo = task.getResult();
                    manager.launchReviewFlow(activity, reviewInfo);
                }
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
