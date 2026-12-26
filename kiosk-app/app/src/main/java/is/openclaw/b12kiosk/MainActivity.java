package is.openclaw.b12kiosk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import java.util.Calendar;

public class MainActivity extends Activity {

    // CHANGE THIS to your dashboard URL before building
    private static final String START_URL = "https://dashboard.example.com/";
    // CHANGE THIS to your own unlock PIN before building
    private static final String UNLOCK_PIN = "1234";

    private WebView webView;
    private FrameLayout rootLayout;
    private PowerManager.WakeLock wakeLock;
    private long lastBackPress = 0;
    private int backTapCount = 0;
    private long lastHomePress = 0;
    private int homeTapCount = 0;
    private Handler maintenanceHandler = new Handler();
    private Runnable dailyRefreshRunnable;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Fullscreen, title-less, always on
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN
            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        );
        // Ensure IME can appear for WebView inputs
        getWindow().setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        );

        rootLayout = new FrameLayout(this);
        rootLayout.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(rootLayout);

        setupWebView();
        scheduleDailyMaintenance();

        // WakeLock to keep CPU alive
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(
            PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE,
            "b12kiosk:WakeLock");

        hideSystemUI();
    }

    private void setupWebView() {
        if (webView != null) {
            rootLayout.removeView(webView);
            webView.destroy();
        }

        webView = new WebView(this);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT));
        // Make WebView focusable so IME appears for input fields
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);
        webView.requestFocus(View.FOCUS_DOWN);

        // LMK Protection: Keep WebView renderer at IMPORTANT priority
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        }

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setGeolocationEnabled(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        String baseUa = settings.getUserAgentString();
        if (baseUa != null && !baseUa.contains("B12Kiosk")) {
            settings.setUserAgentString(baseUa + " B12Kiosk/1.1");
        }

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                // Reject invalid or MitM TLS certificates strictly
                handler.cancel();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && request != null && request.isForMainFrame()) {
                    // Auto-recover after Wi-Fi / router reboot instead of leaving dead error screen on wall
                    maintenanceHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (webView != null) {
                                webView.loadUrl(START_URL);
                            }
                        }
                    }, 15000L);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                view.loadUrl(url);
                return true;
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // Resilient error recovery: Rebuild WebView silently if renderer crashes or LMK kills it
                setupWebView();
                return true;
            }
        });

        rootLayout.addView(webView);
        webView.loadUrl(START_URL);
    }

    private void scheduleDailyMaintenance() {
        dailyRefreshRunnable = new Runnable() {
            @Override
            public void run() {
                Calendar cal = Calendar.getInstance();
                int hour = cal.get(Calendar.HOUR_OF_DAY);
                // Refresh between 04:00 and 04:30 when kiosk is idle to prevent Chromium memory fragmentation
                if (hour == 4 && webView != null) {
                    webView.clearCache(false);
                    webView.reload();
                }
                // Check every 30 minutes
                maintenanceHandler.postDelayed(this, 30 * 60 * 1000L);
            }
        };
        maintenanceHandler.postDelayed(dailyRefreshRunnable, 30 * 60 * 1000L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (wakeLock != null && !wakeLock.isHeld()) {
            wakeLock.acquire();
        }
        hideSystemUI();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        hideSystemUI();
        handleHomePress();
    }

    private void handleHomePress() {
        long now = System.currentTimeMillis();
        // Debounce if multiple triggers fire for the same physical press
        if (now - lastHomePress < 60) {
            return;
        }
        if (now - lastHomePress < 2000) {
            homeTapCount++;
            if (homeTapCount >= 3) {
                homeTapCount = 0;
                if (webView != null) {
                    webView.loadUrl(START_URL);
                }
            }
        } else {
            homeTapCount = 1;
        }
        lastHomePress = now;
    }

    private void hideSystemUI() {
        View decorView = getWindow().getDecorView();
        decorView.setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LOW_PROFILE
        );
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUI();
    }

    @Override
    public void onBackPressed() {
        // 5 rapid back-presses within 2 seconds = PIN prompt
        long now = System.currentTimeMillis();
        if (now - lastBackPress < 2000) {
            backTapCount++;
            if (backTapCount >= 5) {
                backTapCount = 0;
                lastBackPress = now;
                showPinDialog();
                return;
            }
        } else {
            backTapCount = 1;
        }
        lastBackPress = now;

        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        }
    }

    private void showPinDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setHint("PIN");

        new AlertDialog.Builder(this)
            .setTitle("B12 Kiosk")
            .setMessage("Sláðu inn PIN til að opna stillingar")
            .setView(input)
            .setPositiveButton("Í lagi", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    if (UNLOCK_PIN.equals(input.getText().toString().trim())) {
                        showAdminMenu();
                    }
                }
            })
            .setNegativeButton("Hætta við", null)
            .setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override
                public void onDismiss(DialogInterface dialog) {
                    hideSystemUI();
                }
            })
            .show();
    }

    private void showAdminMenu() {
        new AlertDialog.Builder(this)
            .setTitle("B12 Admin")
            .setItems(new CharSequence[]{"Endurhlaða", "Hreinsa cache", "Opna Android stillingar", "Loka appi"},
                new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        switch (which) {
                            case 0:
                                webView.reload();
                                break;
                            case 1:
                                webView.clearCache(true);
                                webView.reload();
                                break;
                            case 2:
                                startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
                                break;
                            case 3:
                                finish();
                                System.exit(0);
                                break;
                        }
                    }
                })
            .show();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_HOME) {
            handleHomePress();
            return true;
        }
        // Block volume keys (leave them pass-through in case user needs them)
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP
            || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false; // let system handle (volume up/down)
        }
        // Back is already handled via onBackPressed
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        if (maintenanceHandler != null && dailyRefreshRunnable != null) {
            maintenanceHandler.removeCallbacks(dailyRefreshRunnable);
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        super.onDestroy();
    }
}
