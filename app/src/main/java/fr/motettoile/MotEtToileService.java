package fr.motettoile;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.service.wallpaper.WallpaperService;
import android.util.Log;
import android.view.SurfaceHolder;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MotEtToileService extends WallpaperService {
    private static final String TAG = "MotEtToileWallpaper";
    private static final String KEY_LAST_DAY = "last_wallpaper_day";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService catalogWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService imageWorker = Executors.newSingleThreadExecutor();
    private final List<ArtEngine> engines = new ArrayList<>();
    private SharedPreferences settings;
    private PowerManager power;
    private Catalog.Current pair;
    private boolean wakePending;
    private boolean destroyed;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                wakePending = true;
                return;
            }
            advanceIfDue();
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener preferenceListener = (preferences, key) -> {
        if (SettingsKeys.KEY_MANUAL_NONCE.equals(key)) {
            wakePending = false;
            if (SettingsKeys.ROTATION_DAILY.equals(rotation())) {
                settings.edit().putString(KEY_LAST_DAY, LocalDate.now().toString()).apply();
            }
            loadPair(false, false);
        } else if (SettingsKeys.KEY_FIT.equals(key) || SettingsKeys.KEY_LOCK_LAYOUT.equals(key) || SettingsKeys.KEY_LOW_LAYOUT.equals(key)) {
            for (ArtEngine engine : engines) {
                engine.redrawIfVisible();
            }
        } else if (SettingsKeys.KEY_ROTATION.equals(key)) {
            wakePending = !isInteractive();
            if (SettingsKeys.ROTATION_DAILY.equals(rotation())) {
                settings.edit().putString(KEY_LAST_DAY, LocalDate.now().toString()).apply();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        settings = getSharedPreferences(SettingsKeys.PREFS, MODE_PRIVATE);
        power = getSystemService(PowerManager.class);
        wakePending = !isInteractive();
        settings.registerOnSharedPreferenceChangeListener(preferenceListener);
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(screenReceiver, filter);
        }
        loadPair(false, true);
    }

    @Override
    public Engine onCreateEngine() {
        return new ArtEngine();
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        unregisterReceiver(screenReceiver);
        settings.unregisterOnSharedPreferenceChangeListener(preferenceListener);
        catalogWorker.shutdownNow();
        imageWorker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private String rotation() {
        return settings.getString(SettingsKeys.KEY_ROTATION, SettingsKeys.ROTATION_WAKE);
    }

    private boolean isInteractive() {
        return power == null || power.isInteractive();
    }

    private boolean hasVisibleWallpaper() {
        for (ArtEngine engine : engines) {
            if (engine.visible && engine.surfaceReady && !engine.isPreview()) {
                return true;
            }
        }
        return false;
    }

    private void advanceIfDue() {
        if (!isInteractive() || !hasVisibleWallpaper()) {
            return;
        }
        String mode = rotation();
        if (SettingsKeys.ROTATION_WAKE.equals(mode) && wakePending) {
            wakePending = false;
            loadPair(true, false);
        } else if (SettingsKeys.ROTATION_DAILY.equals(mode)) {
            String today = LocalDate.now().toString();
            String previous = settings.getString(KEY_LAST_DAY, null);
            if (!today.equals(previous)) {
                settings.edit().putString(KEY_LAST_DAY, today).apply();
                if (previous != null) {
                    loadPair(true, false);
                }
            }
        }
    }

    private void loadPair(boolean advance, boolean refresh) {
        if (destroyed) {
            return;
        }
        long manualNonce = settings.getLong(SettingsKeys.KEY_MANUAL_NONCE, 0L);
        catalogWorker.execute(() -> {
            try {
                Catalog catalog = Catalog.get(getApplicationContext());
                boolean shouldAdvance = advance
                        && manualNonce == settings.getLong(SettingsKeys.KEY_MANUAL_NONCE, 0L);
                Catalog.Current result = shouldAdvance ? catalog.next() : catalog.current();
                main.post(() -> {
                    if (!destroyed) {
                        pair = result;
                        for (ArtEngine engine : engines) {
                            engine.showCurrent();
                        }
                    }
                });
                if (refresh) {
                    catalog.refreshAsync(false);
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not load the current pair", error);
            }
        });
    }

    private final class ArtEngine extends Engine {
        private boolean visible;
        private boolean surfaceReady;
        private int width;
        private int height;
        private volatile int generation;
        private Catalog.Current requestedPair;
        private int requestedWidth;
        private int requestedHeight;
        private Catalog.Current drawnPair;
        private Bitmap drawnImage;

        @Override
        public void onCreate(SurfaceHolder holder) {
            super.onCreate(holder);
            setOffsetNotificationsEnabled(false);
            engines.add(this);
        }

        @Override
        public void onVisibilityChanged(boolean isVisible) {
            visible = isVisible;
            if (visible) {
                advanceIfDue();
                showCurrent();
            } else {
                if (!isPreview() && !isInteractive()) {
                    wakePending = true;
                }
                if (drawnPair != requestedPair) {
                    generation++;
                    requestedPair = null;
                }
            }
        }

        @Override
        public void onSurfaceCreated(SurfaceHolder holder) {
            super.onSurfaceCreated(holder);
            Rect frame = holder.getSurfaceFrame();
            width = frame.width();
            height = frame.height();
            surfaceReady = true;
            advanceIfDue();
            showCurrent();
        }

        @Override
        public void onSurfaceChanged(SurfaceHolder holder, int format, int surfaceWidth, int surfaceHeight) {
            super.onSurfaceChanged(holder, format, surfaceWidth, surfaceHeight);
            width = surfaceWidth;
            height = surfaceHeight;
            advanceIfDue();
            showCurrent();
        }

        @Override
        public void onSurfaceRedrawNeeded(SurfaceHolder holder) {
            super.onSurfaceRedrawNeeded(holder);
            drawFrame();
            if (visible) {
                requestArtwork();
            }
        }

        @Override
        public void onSurfaceDestroyed(SurfaceHolder holder) {
            surfaceReady = false;
            generation++;
            requestedPair = null;
            super.onSurfaceDestroyed(holder);
        }

        @Override
        public void onDestroy() {
            generation++;
            surfaceReady = false;
            visible = false;
            drawnImage = null;
            requestedPair = null;
            engines.remove(this);
            super.onDestroy();
        }

        private void showCurrent() {
            if (visible && surfaceReady) {
                drawFrame();
                requestArtwork();
            }
        }

        private void redrawIfVisible() {
            if (visible) {
                drawFrame();
            }
        }

        private void requestArtwork() {
            Catalog.Current target = pair;
            if (destroyed || target == null || width <= 0 || height <= 0) {
                return;
            }
            if (requestedPair == target && requestedWidth == width && requestedHeight == height) {
                return;
            }
            int imageWidth = width;
            int imageHeight = height;
            requestedPair = target;
            requestedWidth = imageWidth;
            requestedHeight = imageHeight;
            int requestGeneration = ++generation;
            imageWorker.execute(() -> {
                if (requestGeneration != generation) {
                    return;
                }
                Bitmap artwork = null;
                try {
                    artwork = Catalog.get(getApplicationContext()).artwork(target, imageWidth, imageHeight);
                } catch (RuntimeException error) {
                    Log.w(TAG, "Could not load the artwork", error);
                }
                Bitmap result = artwork;
                main.post(() -> {
                    if (destroyed || requestGeneration != generation) {
                        return;
                    }
                    drawnPair = target;
                    drawnImage = result;
                    redrawIfVisible();
                });
            });
        }

        private void drawFrame() {
            if (!surfaceReady || width <= 0 || height <= 0) {
                return;
            }
            SurfaceHolder holder = getSurfaceHolder();
            Canvas canvas = null;
            try {
                canvas = holder.lockCanvas();
                if (canvas != null) {
                    boolean lockLayout = settings.getBoolean(SettingsKeys.KEY_LOCK_LAYOUT, true);
                    Catalog.Current displayed = drawnPair;
                    if (displayed == null) {
                        canvas.drawColor(0xFF293F3C);
                    } else {
                        WallpaperRenderer.draw(canvas, drawnImage, displayed.word.term,
                                displayed.word.kind, displayed.word.definition, displayed.art.title,
                                displayed.art.artist, lockLayout, settings.getBoolean(SettingsKeys.KEY_LOW_LAYOUT, false), settings.getBoolean(SettingsKeys.KEY_FIT, true));
                    }
                }
            } catch (IllegalStateException | IllegalArgumentException error) {
                Log.d(TAG, "Wallpaper surface is unavailable", error);
            } finally {
                if (canvas != null) {
                    try {
                        holder.unlockCanvasAndPost(canvas);
                    } catch (IllegalStateException | IllegalArgumentException error) {
                        Log.d(TAG, "Wallpaper surface closed before drawing completed", error);
                    }
                }
            }
        }
    }
}
