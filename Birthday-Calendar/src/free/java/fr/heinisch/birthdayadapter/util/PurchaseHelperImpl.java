/*
 * Copyright (C) 2025-2026 Matthias Heinisch <birthdayadapter@heinisch.fr>
 *
 * This file is part of Birthday Adapter.
 *
 * Birthday Adapter is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Birthday Adapter is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Birthday Adapter.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package fr.heinisch.birthdayadapter.util;

import static fr.heinisch.birthdayadapter.util.VersionHelper.isFullVersionUnlocked;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesUpdatedListener;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import fr.heinisch.birthdayadapter.BuildConfig;
import fr.heinisch.birthdayadapter.R;

public class PurchaseHelperImpl implements IPurchaseHelper {

    private static final String SKU_FULL_VERSION = "full_version";
    private static volatile String cachedPrice = null;
    private BillingClient billingClient;
    private final AtomicBoolean isBillingClientConnecting = new AtomicBoolean(false);
    private final AtomicBoolean isSilentConnection = new AtomicBoolean(true);
    private final List<Runnable> pendingTasks = new ArrayList<>();
    private WeakReference<Activity> currentActivityRef = new WeakReference<>(null);

    @VisibleForTesting
    static final int MAX_ACKNOWLEDGE_ATTEMPTS = 4;
    private static final long ACKNOWLEDGE_RETRY_BASE_DELAY_MS = 5_000;
    private final Handler retryHandler = new Handler(Looper.getMainLooper());

    private void ensureBillingClient(Context context, boolean silent, Runnable onConnected) {
        if (context instanceof Activity) {
            currentActivityRef = new WeakReference<>((Activity) context);
        }
        boolean alreadyConnected = false;
        synchronized (pendingTasks) {
            if (billingClient != null && billingClient.isReady()) {
                alreadyConnected = true;
            } else {
                if (onConnected != null) {
                    pendingTasks.add(onConnected);
                }
                if (!silent) {
                    isSilentConnection.set(false);
                }
            }
        }

        if (alreadyConnected) {
            if (onConnected != null) {
                onConnected.run();
            }
            return;
        }

        if (isBillingClientConnecting.compareAndSet(false, true)) {
            isSilentConnection.set(silent);
            Context appContext = context.getApplicationContext();

            PurchasesUpdatedListener listener = (billingResult, purchases) -> {
                Activity currentActivity = currentActivityRef.get();
                Context targetContext = (currentActivity != null && !currentActivity.isFinishing() && !currentActivity.isDestroyed())
                        ? currentActivity : appContext;
                if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK && purchases != null) {
                    for (Purchase purchase : purchases) {
                        handlePurchase(targetContext, billingClient, purchase, () -> {});
                    }
                } else if (billingResult.getResponseCode() != BillingClient.BillingResponseCode.USER_CANCELED) {
                    Log.w(Constants.TAG, "Purchases updated with error: " + billingResult.getResponseCode() + " - " + billingResult.getDebugMessage());
                    showError(targetContext, billingResult);
                }
            };

            billingClient = BillingClient.newBuilder(appContext)
                    .setListener(listener)
                    .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                    .build();

            billingClient.startConnection(new BillingClientStateListener() {
                @Override
                public void onBillingSetupFinished(@NonNull BillingResult billingResult) {
                    isBillingClientConnecting.set(false);
                    boolean wasSilent = isSilentConnection.getAndSet(true);

                    List<Runnable> tasksToRun = new ArrayList<>();
                    synchronized (pendingTasks) {
                        if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                            Log.d(Constants.TAG, "BillingClient setup finished.");
                            tasksToRun.addAll(pendingTasks);
                        } else {
                            Log.w(Constants.TAG, "BillingClient setup failed: " + billingResult.getResponseCode() + " - " + billingResult.getDebugMessage());
                            if (!wasSilent) {
                                showError(appContext, billingResult);
                            }
                        }
                        pendingTasks.clear();
                    }
                    for (Runnable task : tasksToRun) {
                        task.run();
                    }
                }

                @Override
                public void onBillingServiceDisconnected() {
                    Log.w(Constants.TAG, "BillingClient disconnected.");
                    isBillingClientConnecting.set(false);
                    isSilentConnection.set(true);
                    synchronized (pendingTasks) {
                        pendingTasks.clear();
                    }
                }
            });
        } else {
            Log.d(Constants.TAG, "BillingClient connection already in progress. Task added to queue.");
        }
    }


    @Override
    public void launchBillingFlow(Activity activity) {
        Log.d(Constants.TAG, "launchBillingFlow called.");
        currentActivityRef = new WeakReference<>(activity);
        if (!BuildConfig.GOOGLE_PLAY_VERSION) {
            Log.d(Constants.TAG, "Billing flow aborted: GOOGLE_PLAY_VERSION is false.");
            return;
        }

        ensureBillingClient(activity, false, () -> {
            QueryProductDetailsParams.Product product = QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(SKU_FULL_VERSION)
                    .setProductType(BillingClient.ProductType.INAPP)
                    .build();
            QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder().setProductList(Collections.singletonList(product)).build();

            billingClient.queryProductDetailsAsync(params, (billingResult, result) -> {
                if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    List<ProductDetails> productDetailsList = result.getProductDetailsList();
                    for (ProductDetails productDetails : productDetailsList) {
                        if (productDetails.getProductId().equals(SKU_FULL_VERSION)) {
                            BillingFlowParams.ProductDetailsParams productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
                                    .setProductDetails(productDetails)
                                    .build();

                            BillingFlowParams flowParams = BillingFlowParams.newBuilder()
                                    .setProductDetailsParamsList(Collections.singletonList(productDetailsParams))
                                    .build();

                            activity.runOnUiThread(() -> {
                                if (!activity.isFinishing() && !activity.isDestroyed()) {
                                    billingClient.launchBillingFlow(activity, flowParams);
                                }
                            });
                            return;
                        }
                    }
                }
                Log.e(Constants.TAG, "Product details query failed: " + billingResult.getResponseCode() + " - " + billingResult.getDebugMessage());
                showError(activity, billingResult);
            });
        });
    }

    @Override
    public void queryProductDetails(Activity activity, OnPriceFoundCallback callback) {
        currentActivityRef = new WeakReference<>(activity);
        if (cachedPrice != null) {
            Log.d(Constants.TAG, "queryProductDetails: Returning cached price " + cachedPrice);
            callback.onPriceFound(cachedPrice);
            return;
        }
        Log.d(Constants.TAG, "queryProductDetails called.");
        ensureBillingClient(activity, true, () -> {
            QueryProductDetailsParams.Product product = QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(SKU_FULL_VERSION)
                    .setProductType(BillingClient.ProductType.INAPP)
                    .build();
            QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder().setProductList(Collections.singletonList(product)).build();

            billingClient.queryProductDetailsAsync(params, (billingResult, result) -> {
                boolean priceFound = false;
                if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    List<ProductDetails> productDetailsList = result.getProductDetailsList();
                    for (ProductDetails productDetails : productDetailsList) {
                        if (productDetails.getProductId().equals(SKU_FULL_VERSION)) {
                            ProductDetails.OneTimePurchaseOfferDetails offerDetails = productDetails.getOneTimePurchaseOfferDetails();
                            if (offerDetails != null) {
                                String price = offerDetails.getFormattedPrice();
                                cachedPrice = price;
                                priceFound = true;
                                activity.runOnUiThread(() -> {
                                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                                        callback.onPriceFound(price);
                                    }
                                });
                            }
                            break;
                        }
                    }
                }

                if (!priceFound) {
                    Log.e(Constants.TAG, "Product details query for price failed: " + billingResult.getResponseCode() + " - " + billingResult.getDebugMessage());
                    if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                        activity.runOnUiThread(callback::onPriceQueryFailed);
                    }
                }
            });
        });
    }


    @Override
    public void verifyAndRestorePurchases(Context context) {
        Log.d(Constants.TAG, "verifyAndRestorePurchases: Starting verification.");
        if (!BuildConfig.GOOGLE_PLAY_VERSION) {
            Log.w(Constants.TAG, "verifyAndRestorePurchases: Skipped, GOOGLE_PLAY_VERSION is false.");
            return;
        }

        ensureBillingClient(context.getApplicationContext(), true, () -> {
            QueryPurchasesParams params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build();
            billingClient.queryPurchasesAsync(params, (billingResult, purchases) -> {
                if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    for (Purchase purchase : purchases) {
                        if (purchase.getProducts().contains(SKU_FULL_VERSION)) {
                            handlePurchase(context, billingClient, purchase, () -> {});
                        }
                    }
                } else {
                    Log.w(Constants.TAG, "verifyAndRestorePurchases failed: " + billingResult.getResponseCode() + " - " + billingResult.getDebugMessage());
                }
            });
        });
    }

    private void handlePurchase(Context context, BillingClient billingClient, Purchase purchase, Runnable onFinishedListener) {
        Log.d(Constants.TAG, "handlePurchase: State is " + purchase.getPurchaseState());
        if (purchase.getPurchaseState() == Purchase.PurchaseState.PURCHASED) {
            unlockFullVersion(context);
            if (!purchase.isAcknowledged()) {
                Log.d(Constants.TAG, "handlePurchase: Purchase is new. Acknowledging...");
                acknowledgeWithRetry(billingClient, purchase.getPurchaseToken(), 1, onFinishedListener);
            } else {
                Log.i(Constants.TAG, "handlePurchase: Purchase already acknowledged.");
                onFinishedListener.run();
            }
        } else {
            Log.w(Constants.TAG, "handlePurchase: Purchase is not in PURCHASED state (state: " + purchase.getPurchaseState() + ").");
            onFinishedListener.run();
        }
    }

    /**
     * Acknowledges a purchase. Google Play refunds purchases that are not acknowledged within
     * three days, while the app is already unlocked, so failures are retried with backoff. If all
     * attempts fail, {@link #verifyAndRestorePurchases(Context)} retries on the next app start.
     */
    @VisibleForTesting
    void acknowledgeWithRetry(BillingClient client, String purchaseToken, int attempt, Runnable onFinished) {
        AcknowledgePurchaseParams params = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(purchaseToken)
                .build();
        client.acknowledgePurchase(params, billingResult -> {
            int responseCode = billingResult.getResponseCode();
            Log.d(Constants.TAG, "acknowledgeWithRetry: attempt " + attempt + ", response " + responseCode);
            if (isAcknowledgeSuccessful(responseCode)) {
                Log.i(Constants.TAG, "acknowledgeWithRetry: Purchase acknowledged.");
                onFinished.run();
            } else if (attempt < MAX_ACKNOWLEDGE_ATTEMPTS) {
                long delay = ACKNOWLEDGE_RETRY_BASE_DELAY_MS << (attempt - 1);
                Log.w(Constants.TAG, "acknowledgeWithRetry: failed (" + responseCode + "), retrying in " + delay + " ms");
                retryHandler.postDelayed(
                        () -> acknowledgeWithRetry(client, purchaseToken, attempt + 1, onFinished), delay);
            } else {
                Log.e(Constants.TAG, "acknowledgeWithRetry: giving up for now (" + responseCode + " - "
                        + billingResult.getDebugMessage() + "), will retry on next app start");
                onFinished.run();
            }
        });
    }

    /**
     * Only OK and ITEM_ALREADY_OWNED mean the purchase is acknowledged. DEVELOPER_ERROR was
     * treated as success before, which hid real failures.
     */
    @VisibleForTesting
    static boolean isAcknowledgeSuccessful(int responseCode) {
        return responseCode == BillingClient.BillingResponseCode.OK
                || responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED;
    }

    private void showError(Context context, BillingResult billingResult) {
        int responseCode = billingResult.getResponseCode();
        Log.e(Constants.TAG, "Billing error - Code: " + responseCode + ", Debug: " + billingResult.getDebugMessage());

        String message;
        if (responseCode == BillingClient.BillingResponseCode.NETWORK_ERROR) {
            message = context.getString(R.string.error_no_network);
        } else if (responseCode == BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE ||
                responseCode == BillingClient.BillingResponseCode.SERVICE_DISCONNECTED ||
                responseCode == BillingClient.BillingResponseCode.BILLING_UNAVAILABLE) {
            message = context.getString(R.string.error_billing_unavailable);
        } else {
            return;
        }

        final String finalMessage = message;
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(context, finalMessage, Toast.LENGTH_LONG).show());
    }

    private void unlockFullVersion(Context context) {
        if (isFullVersionUnlocked(context)) {
            Log.d(Constants.TAG, "unlockFullVersion: Already unlocked, no action taken.");
            return;
        }

        Log.i(Constants.TAG, "unlockFullVersion: Setting full version to purchased.");
        VersionHelper.setFullVersionUnlocked(context, true);
        new AccountHelper(context).triggerFullResync();
    }
}