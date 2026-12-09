package fr.motettoile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.WallpaperManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int PAPER = Color.rgb(245, 240, 231);
    private static final int CREAM = Color.rgb(255, 251, 242);
    private static final int INK = Color.rgb(38, 45, 37);
    private static final int MUTED = Color.rgb(85, 91, 77);
    private static final int FOREST = Color.rgb(39, 52, 43);
    private static final int EDGE = Color.rgb(209, 199, 180);
    private static final Typeface SERIF = Typeface.create("serif", Typeface.NORMAL);
    private static final Typeface BOLD = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final String[] ROTATION_LABELS = {
            "À chaque réveil de l’écran", "Chaque jour", "À la demande"
    };
    private static final String[] ROTATION_VALUES = {
            SettingsKeys.ROTATION_WAKE, SettingsKeys.ROTATION_DAILY, SettingsKeys.ROTATION_MANUAL
    };

    private final ExecutorService images = Executors.newSingleThreadExecutor();
    private Catalog catalog;
    private SharedPreferences settings;
    private PreviewView preview;
    private TextView rotationValue;
    private TextView statistics;
    private Button advance;
    private Button update;
    private Button feed;
    private Button sources;
    private Catalog.Current displayed;
    private int imageRequest;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        settings = getSharedPreferences(SettingsKeys.PREFS, MODE_PRIVATE);
        setContentView(createScreen());
        images.execute(() -> {
            Catalog loaded = Catalog.get(getApplicationContext());
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    catalog = loaded;
                    update.setEnabled(true);
                    feed.setEnabled(true);
                    updateStatistics();
                    show(catalog.current());
                    catalog.refreshAsync(false, this::onCatalogueUpdated);
                }
            });
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        if (catalog != null) {
            show(catalog.current());
        }
    }

    @Override
    protected void onDestroy() {
        imageRequest++;
        images.shutdownNow();
        super.onDestroy();
    }

    private View createScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        if (Build.VERSION.SDK_INT >= 35) {
            scroll.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                );
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }

        FrameLayout columnFrame = new FrameLayout(this);
        scroll.addView(columnFrame, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        LinearLayout page = vertical();
        page.setPadding(dp(24), dp(20), dp(24), dp(32));
        int availableWidth = getResources().getDisplayMetrics().widthPixels;
        FrameLayout.LayoutParams pageParams = new FrameLayout.LayoutParams(
                Math.min(availableWidth, dp(520)), FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        columnFrame.addView(page, pageParams);
        columnFrame.addOnLayoutChangeListener((view, left, top, right, bottom,
                                               oldLeft, oldTop, oldRight, oldBottom) -> {
            int targetWidth = Math.min(right - left, dp(520));
            if (targetWidth > 0 && page.getLayoutParams().width != targetWidth) {
                FrameLayout.LayoutParams layout = (FrameLayout.LayoutParams) page.getLayoutParams();
                layout.width = targetWidth;
                page.setLayoutParams(layout);
            }
        });

        TextView title = label("Mot & Toile", 32, INK, SERIF);
        setHeading(title);
        append(page, title, 0);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(FOREST);
        preview = new PreviewView();
        frame.addView(preview, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        int usableHeight = getResources().getConfiguration().screenHeightDp;
        int previewHeight = Math.min(465, Math.max(300, (int) (usableHeight * 0.53)));
        LinearLayout.LayoutParams frameParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(previewHeight));
        frameParams.topMargin = dp(16);
        page.addView(frame, frameParams);

        Button apply = action("Activer le fond animé", true);
        apply.setOnClickListener(v -> chooseWallpaper());
        append(page, apply, 16);
        TextView destination = label("Choisis l’écran de verrouillage "
                + "ou les deux écrans si Android les associe.", 13, MUTED, null);
        destination.setGravity(Gravity.CENTER_HORIZONTAL);
        append(page, destination, 8);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        advance = action("Changer de duo", false);
        advance.setEnabled(false);
        advance.setOnClickListener(v -> next());
        sources = action("Détails et sources", false);
        sources.setEnabled(false);
        sources.setOnClickListener(v -> showSources());
        addWeighted(buttons, advance, 0);
        addWeighted(buttons, sources, 8);
        append(page, buttons, 8);

        View rule = new View(this);
        rule.setBackgroundColor(EDGE);
        LinearLayout.LayoutParams ruleParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        ruleParams.topMargin = dp(28);
        page.addView(rule, ruleParams);

        TextView preferences = label("Réglages", 28, INK, SERIF);
        setHeading(preferences);
        append(page, preferences, 16);
        LinearLayout settingsPanel = vertical();
        append(page, settingsPanel, 8);

        LinearLayout rotationRow = vertical();
        rotationRow.setMinimumHeight(dp(56));
        rotationRow.setGravity(Gravity.CENTER_VERTICAL);
        rotationRow.setBackground(ripple(Color.TRANSPARENT, 8, Color.TRANSPARENT));
        rotationRow.setFocusable(true);
        rotationRow.setOnClickListener(v -> chooseRotation());
        append(rotationRow, label("Renouveler le duo", 15, INK, BOLD), 0);
        rotationValue = label(ROTATION_LABELS[rotationIndex()], 13, MUTED, null);
        append(rotationRow, rotationValue, 4);
        rotationRow.setContentDescription("Renouveler le duo, " + rotationValue.getText());
        rotationValue.setTag(rotationRow);
        append(settingsPanel, rotationRow, 0);

        append(settingsPanel, toggle("Afficher le tableau en entier",
                SettingsKeys.KEY_FIT, true, preview::invalidate), 4);
        append(settingsPanel, toggle("Réserver la place de l’horloge",
                SettingsKeys.KEY_LOCK_LAYOUT, true, preview::invalidate), 4);

        append(settingsPanel, toggle("Grande horloge · placer le texte tout en bas",
                SettingsKeys.KEY_LOW_LAYOUT, false, preview::invalidate), 4);
        append(settingsPanel, label("Si l’heure masque le mot, active cette option ou choisis une horloge plus petite dans Android.", 13, MUTED, null), 4);

        append(settingsPanel, toggle("Téléchargements en Wi-Fi uniquement",
                SettingsKeys.KEY_WIFI_ONLY, true,
                () -> {
                    if (catalog != null) {
                        catalog.refreshAsync(false, this::onCatalogueUpdated);
                    }
                }), 4);

        TextView catalogueHeading = label("Catalogue", 28, INK, SERIF);
        setHeading(catalogueHeading);
        append(page, catalogueHeading, 24);
        statistics = label("Chargement du catalogue…", 14, MUTED, null);
        statistics.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        append(page, statistics, 4);

        update = action(getString(R.string.catalog_update), false);
        update.setEnabled(false);
        update.setOnClickListener(v -> refreshCatalogue());
        append(page, update, 12);
        feed = action("Adresse du catalogue", false);
        feed.setEnabled(false);
        feed.setOnClickListener(v -> editFeed());
        append(page, feed, 8);
        return scroll;
    }

    private void chooseWallpaper() {
        Intent wallpaper = new Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER);
        wallpaper.putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                new ComponentName(this, MotEtToileService.class));
        try {
            startActivity(wallpaper);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            try {
                startActivity(new Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER));
            } catch (ActivityNotFoundException | SecurityException chooserUnavailable) {
                Toast.makeText(this, "Ce téléphone ne propose pas de sélecteur de fonds animés.",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private void next() {
        advance.setEnabled(false);
        Catalog.Current next = catalog.next();
        settings.edit().putLong(SettingsKeys.KEY_MANUAL_NONCE, System.currentTimeMillis()).apply();
        show(next);
    }

    private void show(Catalog.Current current) {
        if (isDestroyed()) {
            return;
        }
        if (displayed != null && displayed.word == current.word && displayed.art == current.art
                && preview.artwork != null) {
            advance.setEnabled(true);
            return;
        }
        int request = ++imageRequest;
        int maxDimension = Math.min(getResources().getDisplayMetrics().widthPixels, 1024);
        images.execute(() -> {
            Bitmap bitmap = catalog.artwork(current, maxDimension, Math.min(1650, maxDimension * 2));
            runOnUiThread(() -> applyPreview(request, current, bitmap));
        });
    }

    private void applyPreview(int request, Catalog.Current current, Bitmap artwork) {
        if (request != imageRequest || isDestroyed()) {
            return;
        }
        displayed = current;
        preview.artwork = artwork;
        preview.setContentDescription("Aperçu du fond d’écran. " + current.word.term + ". "
                + current.word.definition + " " + current.art.title + ". " + current.art.artist + ".");
        preview.invalidate();
        advance.setEnabled(true);
        sources.setEnabled(true);
    }

    private void chooseRotation() {
        new AlertDialog.Builder(this)
                .setTitle("Renouveler le duo")
                .setSingleChoiceItems(ROTATION_LABELS, rotationIndex(), (dialog, choice) -> {
                    settings.edit().putString(SettingsKeys.KEY_ROTATION, ROTATION_VALUES[choice]).apply();
                    rotationValue.setText(ROTATION_LABELS[choice]);
                    ((View) rotationValue.getTag()).setContentDescription(
                            "Renouveler le duo, " + rotationValue.getText());
                    dialog.dismiss();
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private int rotationIndex() {
        String current = settings.getString(SettingsKeys.KEY_ROTATION, SettingsKeys.ROTATION_WAKE);
        for (int i = 0; i < ROTATION_VALUES.length; i++) {
            if (ROTATION_VALUES[i].equals(current)) {
                return i;
            }
        }
        return 0;
    }

    private void showSources() {
        if (displayed == null) {
            return;
        }
        Catalog.Current pair = displayed;
        ScrollView scroll = new ScrollView(this);
        LinearLayout credits = vertical();
        credits.setPadding(dp(24), dp(10), dp(24), dp(12));
        scroll.addView(credits);

        TextView term = label(pair.word.term, 24, INK, SERIF);
        setHeading(term);
        append(credits, term, 0);
        if (!TextUtils.isEmpty(pair.word.example)) {
            append(credits, label(pair.word.example, 15, INK, SERIF), 3);
        }
        addCredit(credits, pair.word.adapted ? "Définition adaptée" : "", 6);
        addCredit(credits, pair.word.attribution, 3);
        addCredit(credits, pair.word.license, 3);
        addSource(credits, "Voir la source du mot", pair.word.sourceUrl);
        addSource(credits, "Consulter la licence de la définition", pair.word.licenseUrl);

        if (!TextUtils.isEmpty(pair.art.title)) {
            TextView title = label(pair.art.title, 24, INK, SERIF);
            setHeading(title);
            append(credits, title, 20);
            addCredit(credits, pair.art.artist, 4);
            addCredit(credits, pair.art.date, 3);
            addCredit(credits, pair.art.license, 3);
            addSource(credits, "Voir la fiche de l’œuvre", pair.art.sourceUrl);
        }
        new AlertDialog.Builder(this)
                .setTitle("Sources du duo")
                .setView(scroll)
                .setNegativeButton("Fermer", null)
                .show();
    }

    private void addCredit(LinearLayout credits, String text, int margin) {
        if (!TextUtils.isEmpty(text)) {
            append(credits, label(text, 14, MUTED, null), margin);
        }
    }

    private void addSource(LinearLayout credits, String label, String rawUrl) {
        Uri url = checkedHttps(rawUrl);
        if (url != null) {
            Button link = action(label, false);
            link.setOnClickListener(v -> openSource(url));
            append(credits, link, 6);
        }
    }

    private static Uri checkedHttps(String address) {
        if (TextUtils.isEmpty(address)) {
            return null;
        }
        Uri url = Uri.parse(address);
        return "https".equalsIgnoreCase(url.getScheme()) && !TextUtils.isEmpty(url.getHost())
                ? url : null;
    }

    private void openSource(Uri url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, url));
        } catch (ActivityNotFoundException | SecurityException noBrowser) {
            Toast.makeText(this, "Aucun navigateur disponible.", Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshCatalogue() {
        update.setEnabled(false);
        update.setText(R.string.catalog_updating);
        long before = catalog.stats().lastRefresh;
        catalog.refreshAsync(true, () -> {
            if (isDestroyed()) {
                return;
            }
            update.setEnabled(true);
            update.setText(R.string.catalog_update);
            onCatalogueUpdated();
            if (catalog.stats().lastRefresh <= before) {
                Toast.makeText(this, "Le catalogue est inchangé. Vérifie la connexion si le problème persiste.",
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private void onCatalogueUpdated() {
        if (!isDestroyed()) {
            updateStatistics();
            show(catalog.current());
        }
    }

    private void updateStatistics() {
        Catalog.Stats stats = catalog.stats();
        Locale locale = Locale.FRANCE;
        NumberFormat numbers = NumberFormat.getIntegerInstance(locale);
        String counts = numbers.format(stats.words) + " entrées de vocabulaire · "
                + numbers.format(stats.arts) + " œuvres au catalogue";
        counts += "\n" + numbers.format(stats.availableArts) + " œuvres disponibles hors ligne";
        if (stats.lastRefresh > 0) {
            String date = DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
                    .format(new Date(stats.lastRefresh));
            counts += "\nDernière actualisation le " + date;
        }
        statistics.setText(counts);
    }

    private void editFeed() {
        EditText url = new EditText(this);
        url.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        url.setSingleLine(true);
        url.setImeOptions(EditorInfo.IME_ACTION_DONE);
        url.setHint("https://…/catalogue.json");
        url.setText(catalog.getFeedUrl());
        LinearLayout form = vertical();
        form.setPadding(dp(24), dp(5), dp(24), 0);
        append(form, url, 0);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Adresse du catalogue")
                .setMessage("Si tu disposes d’un catalogue complémentaire, saisis son adresse HTTPS. "
                        + "Laisse ce champ vide pour utiliser le catalogue par défaut.")
                .setView(form)
                .setPositiveButton("Enregistrer", null)
                .setNegativeButton("Annuler", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                catalog.setFeedUrl(url.getText().toString().trim());
                dialog.dismiss();
                refreshCatalogue();
            } catch (IllegalArgumentException invalid) {
                url.setError("Saisis une adresse HTTPS valide.");
            }
        });
    }

    private Switch toggle(String text, String key, boolean defaultValue, Runnable updated) {
        Switch toggle = new Switch(this);
        toggle.setText(text);
        toggle.setTextColor(INK);
        toggle.setTextSize(14);
        toggle.setMinimumHeight(dp(52));
        toggle.setSwitchPadding(dp(16));
        toggle.setChecked(settings.getBoolean(key, defaultValue));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            settings.edit().putBoolean(key, checked).apply();
            updated.run();
        });
        return toggle;
    }

    private Button action(String title, boolean primary) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextSize(primary ? 15 : 14);
        button.setTypeface(BOLD);
        button.setTextColor(new ColorStateList(
                new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {MUTED, primary ? CREAM : INK}));
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(primary ? 52 : 48));
        button.setBackground(ripple(primary ? FOREST : Color.TRANSPARENT, 4, Color.TRANSPARENT));
        button.setPadding(dp(8), dp(8), dp(8), dp(8));
        button.setStateListAnimator(null);
        return button;
    }

    private void addWeighted(LinearLayout row, View view, int left) {
        LinearLayout.LayoutParams parameters = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        parameters.leftMargin = dp(left);
        row.addView(view, parameters);
    }

    private TextView label(String content, int size, int color, Typeface font) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(size);
        view.setTextColor(color);
        if (font != null) {
            view.setTypeface(font);
        }
        return view;
    }

    private void append(LinearLayout column, View child, int margin) {
        LinearLayout.LayoutParams parameters = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        parameters.topMargin = dp(margin);
        column.addView(child, parameters);
    }

    private void setHeading(View view) {
        if (Build.VERSION.SDK_INT >= 28) {
            view.setAccessibilityHeading(true);
        }
    }

    private LinearLayout vertical() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private GradientDrawable box(int background, int corner, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(background);
        shape.setCornerRadius(dp(corner));
        if (stroke != Color.TRANSPARENT) {
            shape.setStroke(dp(1), stroke);
        }
        return shape;
    }

    private RippleDrawable ripple(int fill, int corner, int stroke) {
        return new RippleDrawable(ColorStateList.valueOf(0x304B6250),
                box(fill, corner, stroke), box(Color.WHITE, corner, Color.TRANSPARENT));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class PreviewView extends View {
        private Bitmap artwork;

        PreviewView() {
            super(MainActivity.this);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            setContentDescription("Chargement de l’aperçu");
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (displayed == null) {
                canvas.drawColor(FOREST);
                return;
            }
            WallpaperRenderer.draw(canvas, getWidth(), getHeight(), artwork, displayed.word.term,
                    displayed.word.kind, displayed.word.definition, displayed.art.title,
                    displayed.art.artist, settings.getBoolean(SettingsKeys.KEY_LOCK_LAYOUT, true),
                    settings.getBoolean(SettingsKeys.KEY_LOW_LAYOUT, false), settings.getBoolean(SettingsKeys.KEY_FIT, true));
        }
    }
}
