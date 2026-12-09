package fr.motettoile;

import android.annotation.SuppressLint;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Local catalog and rotation state shared by the wallpaper and its settings. */
public final class Catalog {
    private static final String TAG = "MotEtToileCatalog";
    private static final String STATE_PREFS = "mot_et_toile_catalog";
    private static final int CATALOG_JOB = 183141;
    private static final long DAY = 24 * 60 * 60 * 1000L;
    private static final long ATTEMPT_INTERVAL = 6 * 60 * 60 * 1000L;
    private static final long MIN_MANUAL_INTERVAL = 60 * 1000L;
    private static final int JSON_LIMIT = 8 * 1024 * 1024;
    private static final int IMAGE_LIMIT = 8 * 1024 * 1024;
    private static final long CACHE_LIMIT = 60L * 1024 * 1024;
    private static final int IMAGE_BATCH_SIZE = 8;

    // The catalog only holds the application context.
    @SuppressLint("StaticFieldLeak")
    private static Catalog instance;

    private final Context context;
    private final SharedPreferences state;
    private final File imageCache;
    private final AtomicFile museumFile;
    private final AtomicFile feedFile;
    private final Object lock = new Object();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "mot-et-toile-catalog"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Entries bundled = new Entries();
    private final List<String> wordsToShow = new ArrayList<>();
    private final List<String> artToShow = new ArrayList<>();
    private final List<Runnable> refreshCallbacks = new ArrayList<>();

    private Entries museum = new Entries();
    private Entries feed = new Entries();
    private Entries merged = new Entries();
    private Map<String, Art> availableArt = new LinkedHashMap<>();
    private Current current;
    private String feedOverride;
    private boolean refreshing;
    private long lastAttempt;
    private long lastRefresh;

    public static synchronized Catalog get(Context context) {
        if (instance == null) {
            instance = new Catalog(context.getApplicationContext());
        }
        return instance;
    }

    private Catalog(Context context) {
        this.context = context;
        this.state = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
        this.imageCache = new File(context.getCacheDir(), "catalog-art");
        this.museumFile = new AtomicFile(new File(context.getFilesDir(), "catalog-museums.json"));
        this.feedFile = new AtomicFile(new File(context.getFilesDir(), "catalog-feed.json"));
        feedOverride = state.getString("feed_override", "");
        lastRefresh = state.getLong("last_refresh", 0);
        lastAttempt = state.getLong("last_attempt", 0);
        readBundled();
        JSONObject museumCache = readCache(museumFile);
        JSONObject feedCache = readCache(feedFile);
        museum = parseEntries(museumCache, false);
        if (effectiveFeedUrl().equals(feedCache.optString("url")) && !effectiveFeedUrl().isEmpty()) {
            feed = parseEntries(feedCache, false);
        }
        rebuildCatalog();
        Word savedWord = merged.words.get(state.getString("current_word", ""));
        Art savedArt = availableArt.get(state.getString("current_art", ""));
        if (savedWord != null && savedArt != null) {
            current = new Current(savedWord, savedArt);
        }
    }

    public Current current() {
        synchronized (lock) {
            if (current == null) {
                return next();
            }
            if (!hasArtwork(current.art) && !availableArt.isEmpty()) {
                rebuildCatalog();
                return current == null ? next() : current;
            }
            return current;
        }
    }

    public Current next() {
        synchronized (lock) {
            String previousWord = current == null ? "" : current.word.id;
            String previousArt = current == null ? "" : current.art.id;
            Word word = takeNext(merged.words, wordsToShow, previousWord);
            if (word == null) {
                word = new Word("fallback", "céruléen", "D’un bleu qui rappelle le ciel.",
                        "adjectif", "", "", "", "", "", false);
            }
            Art art = takeNext(availableArt, artToShow, previousArt);
            if (art != null && !hasArtwork(art)) {
                rebuildCatalog();
                art = takeNext(availableArt, artToShow, previousArt);
            }
            if (art == null) {
                art = new Art("fallback", "", "", "", "", "", "", "");
            }
            current = new Current(word, art);
            state.edit().putString("current_word", word.id).putString("current_art", art.id).apply();
            return current;
        }
    }

    private static <T> T takeNext(Map<String, T> entries, List<String> remaining, String previous) {
        if (remaining.isEmpty()) {
            remaining.addAll(entries.keySet());
            Collections.shuffle(remaining);
            int last = remaining.size() - 1;
            if (last > 0 && remaining.get(last).equals(previous)) {
                Collections.swap(remaining, 0, last);
            }
        }
        return remaining.isEmpty() ? null : entries.get(remaining.remove(remaining.size() - 1));
    }

    /** Decode an image at a resolution close to the requested dimensions. Call off the main thread. */
    public Bitmap artwork(Current selection, int width, int height) {
        if (selection == null) {
            return null;
        }
        Art art = selection.art;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            try (InputStream source = openArtwork(art)) {
                if (source == null) {
                    return null;
                }
                BitmapFactory.decodeStream(source, null, options);
            }
            if (!validDimensions(options)) {
                return null;
            }
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            int maxRequested = Math.max(720, Math.max(width, height));
            while (Math.max(options.outWidth, options.outHeight) / (options.inSampleSize * 2)
                    >= maxRequested) {
                options.inSampleSize *= 2;
            }
            try (InputStream source = openArtwork(art)) {
                Bitmap result = source == null ? null : BitmapFactory.decodeStream(source, null, options);
                if (result != null && art.assetPath.isEmpty()) {
                    cacheFile(art).setLastModified(System.currentTimeMillis());
                }
                return result;
            }
        } catch (IOException e) {
            return null;
        }
    }

    private InputStream openArtwork(Art art) throws IOException {
        if (!art.assetPath.isEmpty()) {
            return context.getAssets().open(art.assetPath);
        }
        if (!art.imageUrl.isEmpty()) {
            return new FileInputStream(cacheFile(art));
        }
        return null;
    }

    public Stats stats() {
        synchronized (lock) {
            return new Stats(merged.words.size(), merged.arts.size(), availableArt.size(), lastRefresh);
        }
    }

    public String getFeedUrl() {
        synchronized (lock) {
            return feedOverride;
        }
    }

    private String effectiveFeedUrl() {
        return feedOverride.isEmpty() ? httpsUrl(BuildConfig.CATALOG_URL) : feedOverride;
    }

    public void setFeedUrl(String address) {
        String requested = address == null ? "" : address.trim();
        String normalized = httpsUrl(requested);
        if (!requested.isEmpty() && normalized.isEmpty()) {
            throw new IllegalArgumentException("Saisis une URL HTTPS valide.");
        }
        synchronized (lock) {
            if (feedOverride.equals(normalized)) {
                return;
            }
            feedOverride = normalized;
            feed = new Entries();
            lastAttempt = 0;
            state.edit().putString("feed_override", normalized).remove("last_attempt").apply();
            rebuildCatalog();
        }
    }

    public void scheduleRefresh() {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler == null) {
            return;
        }
        int network = wifiOnly() ? JobInfo.NETWORK_TYPE_UNMETERED : JobInfo.NETWORK_TYPE_ANY;
        JobInfo existing = scheduler.getPendingJob(CATALOG_JOB);
        if (existing != null && existing.getNetworkType() == network) {
            return;
        }
        JobInfo job = new JobInfo.Builder(CATALOG_JOB, new ComponentName(context, CatalogJobService.class))
                .setRequiredNetworkType(network)
                .setPeriodic(DAY)
                .setPersisted(true)
                .build();
        try {
            scheduler.schedule(job);
        } catch (IllegalArgumentException | IllegalStateException e) {
            Log.w(TAG, "Actualisation Android non planifiée", e);
        }
    }

    public void refreshAsync(boolean force) {
        refreshAsync(force, null);
    }

    /** Completion, when provided, runs on the main thread, including after a skipped refresh. */
    public void refreshAsync(boolean force, Runnable completion) {
        scheduleRefresh();
        synchronized (lock) {
            if (refreshing) {
                if (completion != null) {
                    refreshCallbacks.add(completion);
                }
                return;
            }
            long now = System.currentTimeMillis();
            long sinceAttempt = now - lastAttempt;
            long interval = force ? MIN_MANUAL_INTERVAL
                    : now - lastRefresh < DAY ? DAY : ATTEMPT_INTERVAL;
            if ((sinceAttempt >= 0 && sinceAttempt < interval) || !canDownload()) {
                if (completion != null) {
                    main.post(completion);
                }
                return;
            }
            refreshing = true;
            lastAttempt = now;
            state.edit().putLong("last_attempt", now).apply();
            if (completion != null) {
                refreshCallbacks.add(completion);
            }
        }
        worker.execute(this::refresh);
    }

    private void refresh() {
        boolean updated = false;
        String feedUrl;
        synchronized (lock) {
            feedUrl = effectiveFeedUrl();
        }
        try {
            if (!feedUrl.isEmpty()) {
                updated = refreshFeed(feedUrl);
            }
            if (canDownload()) {
                updated = refreshMuseums() || updated;
                cacheNewImages();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Actualisation interrompue", e);
        } finally {
            List<Runnable> callbacks = Collections.emptyList();
            synchronized (lock) {
                if (updated) {
                    lastRefresh = System.currentTimeMillis();
                    state.edit().putLong("last_refresh", lastRefresh).apply();
                }
                rebuildCatalog();
                if (!feedUrl.equals(effectiveFeedUrl()) && canDownload()) {
                    worker.execute(this::refresh);
                } else {
                    refreshing = false;
                    callbacks = new ArrayList<>(refreshCallbacks);
                    refreshCallbacks.clear();
                }
            }
            for (Runnable callback : callbacks) {
                main.post(callback);
            }
        }
    }

    private boolean refreshFeed(String url) {
        try {
            JSONObject remote = CatalogNetwork.object(url, JSON_LIMIT);
            Entries parsed = parseEntries(remote, false);
            if (parsed.words.isEmpty() && parsed.arts.isEmpty()) {
                return false;
            }
            JSONObject snapshot = encodeEntries(parsed).put("url", url);
            synchronized (lock) {
                if (!url.equals(effectiveFeedUrl())) {
                    return false;
                }
            }
            writeCache(feedFile, snapshot);
            synchronized (lock) {
                if (!url.equals(effectiveFeedUrl())) {
                    return false;
                }
                feed = parsed;
                rebuildCatalog();
            }
            return true;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Flux éditorial indisponible", e);
            return false;
        }
    }

    private boolean refreshMuseums() {
        List<Art> paintings;
        Set<String> knownIds;
        synchronized (lock) {
            knownIds = new HashSet<>(merged.arts.keySet());
        }
        try {
            int round = state.getInt("met_round", 0);
            paintings = CatalogNetwork.metPaintings(round, knownIds::contains, this::canDownload);
            state.edit().putInt("met_round", round + 1).apply();
        } catch (IOException | JSONException e) {
            Log.d(TAG, "Collection du Met indisponible", e);
            if (!canDownload()) {
                return false;
            }
            try {
                int page = state.getInt("cleveland_page", 0);
                CatalogNetwork.ClevelandPage result = CatalogNetwork.clevelandPaintings(page);
                state.edit().putInt("cleveland_page", result.nextPage).apply();
                paintings = result.art;
            } catch (IOException | JSONException clevelandError) {
                Log.d(TAG, "Collection de Cleveland indisponible", clevelandError);
                return false;
            }
        }
        if (paintings.isEmpty()) {
            return true;
        }
        Entries known = new Entries();
        synchronized (lock) {
            known.arts.putAll(museum.arts);
        }
        try {
            for (Art art : paintings) {
                known.arts.put(art.id, art);
            }
            while (known.arts.size() > 5000) {
                known.arts.remove(known.arts.keySet().iterator().next());
            }
            writeCache(museumFile, encodeEntries(known));
            synchronized (lock) {
                museum = known;
                rebuildCatalog();
            }
            return true;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Catalogue des musées non enregistré", e);
            return false;
        }
    }

    private void cacheNewImages() {
        List<Art> candidates = new ArrayList<>();
        Set<String> cached = cachedImageNames();
        synchronized (lock) {
            for (Art art : merged.arts.values()) {
                if (art.assetPath.isEmpty() && !art.imageUrl.isEmpty() && !cached.contains(art.cacheKey)) {
                    candidates.add(art);
                }
            }
        }
        Collections.shuffle(candidates);
        if (!imageCache.isDirectory() && !imageCache.mkdirs()) {
            return;
        }
        int attempts = Math.min(candidates.size(), IMAGE_BATCH_SIZE);
        for (int i = 0; i < attempts && canDownload(); i++) {
            Art art = candidates.get(i);
            File destination = cacheFile(art);
            File temporary = new File(imageCache, destination.getName() + ".part");
            try {
                CatalogNetwork.downloadImage(art.imageUrl, temporary, IMAGE_LIMIT);
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(temporary.toString(), bounds);
                if (validDimensions(bounds) && !temporary.renameTo(destination)) {
                    Log.d(TAG, "Impossible de conserver une image du catalogue");
                }
            } catch (IOException e) {
                Log.d(TAG, "Image du catalogue indisponible", e);
            } finally {
                temporary.delete();
            }
        }
        pruneImageCache();
    }

    private static boolean validDimensions(BitmapFactory.Options bounds) {
        return bounds.outWidth > 0 && bounds.outHeight > 0
                && bounds.outWidth <= 12000 && bounds.outHeight <= 12000
                && (long) bounds.outWidth * bounds.outHeight <= 60_000_000L;
    }

    private void pruneImageCache() {
        File[] images = imageCache.listFiles();
        if (images == null) {
            return;
        }
        Arrays.sort(images, Comparator.comparingLong(File::lastModified));
        File protectedFile;
        synchronized (lock) {
            protectedFile = current == null ? null : cacheFile(current.art);
        }
        long bytes = 0;
        for (File file : images) {
            bytes += file.length();
        }
        for (File file : images) {
            if (bytes <= CACHE_LIMIT) {
                return;
            }
            if (file.equals(protectedFile)) {
                continue;
            }
            long size = file.length();
            if (file.delete()) {
                bytes -= size;
            }
        }
    }

    private File cacheFile(Art art) {
        return new File(imageCache, art.cacheKey);
    }

    private boolean wifiOnly() {
        return context.getSharedPreferences(SettingsKeys.PREFS, Context.MODE_PRIVATE)
                .getBoolean(SettingsKeys.KEY_WIFI_ONLY, true);
    }

    private boolean canDownload() {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) {
            return false;
        }
        Network active = manager.getActiveNetwork();
        if (active == null) {
            return false;
        }
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(active);
        return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && (!wifiOnly() || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI));
    }

    private void rebuildCatalog() {
        Entries next = new Entries();
        next.words.putAll(bundled.words);
        next.words.putAll(feed.words);
        next.arts.putAll(bundled.arts);
        next.arts.putAll(museum.arts);
        next.arts.putAll(feed.arts);
        // Bundled images remain usable even if a feed lists the same works as online-only.
        for (Art art : bundled.arts.values()) {
            if (!art.assetPath.isEmpty()) {
                next.arts.put(art.id, art);
            }
        }
        Map<String, Art> playable = new LinkedHashMap<>();
        Set<String> cached = cachedImageNames();
        for (Art art : next.arts.values()) {
            if (!art.assetPath.isEmpty() || cached.contains(art.cacheKey)) {
                playable.put(art.id, art);
            }
        }
        updateQueue(wordsToShow, merged.words, next.words);
        updateQueue(artToShow, availableArt, playable);
        merged = next;
        availableArt = playable;
        if (current != null) {
            Word revisedWord = merged.words.get(current.word.id);
            Art revisedArt = availableArt.get(current.art.id);
            if (revisedWord == null || revisedArt == null) {
                current = null;
            } else if (revisedWord != current.word || revisedArt != current.art) {
                current = new Current(revisedWord, revisedArt);
            }
        }
    }

    private boolean hasArtwork(Art art) {
        return !art.assetPath.isEmpty() || (!art.imageUrl.isEmpty() && cacheFile(art).isFile());
    }

    private Set<String> cachedImageNames() {
        String[] files = imageCache.list();
        return files == null ? Collections.emptySet() : new HashSet<>(Arrays.asList(files));
    }

    private static <T> void updateQueue(List<String> queue, Map<String, T> previous, Map<String, T> next) {
        if (queue.isEmpty() || previous.keySet().equals(next.keySet())) {
            return;
        }
        queue.removeIf(id -> !next.containsKey(id));
        List<String> added = new ArrayList<>();
        for (String id : next.keySet()) {
            if (!previous.containsKey(id)) {
                added.add(id);
            }
        }
        Collections.shuffle(added);
        queue.addAll(added);
    }

    private void readBundled() {
        try (InputStream words = context.getAssets().open("words.json")) {
            Object root = new JSONTokener(readUtf8(words, JSON_LIMIT)).nextValue();
            JSONArray list = root instanceof JSONArray ? (JSONArray) root
                    : ((JSONObject) root).optJSONArray("words");
            bundled.words.putAll(parseEntries(new JSONObject().put("words", list), true).words);
        } catch (IOException | JSONException | ClassCastException e) {
            Log.e(TAG, "Lexique embarqué indisponible", e);
        }
        try (InputStream arts = context.getAssets().open("artworks.json")) {
            Object root = new JSONTokener(readUtf8(arts, JSON_LIMIT)).nextValue();
            JSONObject document = root instanceof JSONArray ? new JSONObject().put("artworks", root)
                    : (JSONObject) root;
            bundled.arts.putAll(parseEntries(document, true).arts);
        } catch (IOException | JSONException | ClassCastException e) {
            Log.e(TAG, "Œuvres embarquées indisponibles", e);
        }
    }

    private static Entries parseEntries(JSONObject document, boolean bundled) {
        Entries parsed = new Entries();
        JSONArray words = document.optJSONArray("words");
        if (words != null) {
            for (int i = 0; i < Math.min(words.length(), 15_000); i++) {
                JSONObject node = words.optJSONObject(i);
                if (node == null) {
                    continue;
                }
                String id = field(node, "id", 100);
                String term = field(node, "term", 100);
                String definition = field(node, "definition", 500);
                if (!id.isEmpty() && !term.isEmpty() && !definition.isEmpty()) {
                    parsed.words.put(id, new Word(id, term, definition, field(node, "kind", 80),
                            field(node, "example", 500), httpsUrl(node.optString("sourceUrl")),
                            field(node, "attribution", 200), field(node, "license", 128),
                            httpsUrl(node.optString("licenseUrl")), node.optBoolean("adapted")));
                }
            }
        }
        JSONArray arts = document.optJSONArray("artworks");
        if (arts != null) {
            for (int i = 0; i < Math.min(arts.length(), 15_000); i++) {
                JSONObject node = arts.optJSONObject(i);
                if (node == null) {
                    continue;
                }
                String id = field(node, "id", 100);
                String title = field(node, "title", 240);
                String path = node.optString("assetPath");
                if (!bundled || !path.matches("artworks/[A-Za-z0-9._-]+[.](webp|jpg|jpeg|png)")) {
                    path = "";
                }
                String image = httpsUrl(node.optString("imageUrl"));
                String license = field(node, "license", 128);
                String source = httpsUrl(node.optString("sourceUrl"));
                if (!id.isEmpty() && !title.isEmpty() && (!path.isEmpty() || !image.isEmpty())
                        && !license.isEmpty() && !source.isEmpty()) {
                    parsed.arts.put(id, new Art(id, title, field(node, "artist", 160),
                            field(node, "date", 100), source, license, image, path));
                }
            }
        }
        return parsed;
    }

    private static JSONObject encodeEntries(Entries entries) throws JSONException {
        JSONArray words = new JSONArray();
        for (Word word : entries.words.values()) {
            words.put(new JSONObject().put("id", word.id).put("term", word.term)
                    .put("definition", word.definition).put("kind", word.kind)
                    .put("example", word.example).put("sourceUrl", word.sourceUrl)
                    .put("attribution", word.attribution).put("license", word.license)
                    .put("licenseUrl", word.licenseUrl).put("adapted", word.adapted));
        }
        JSONArray artworks = new JSONArray();
        for (Art art : entries.arts.values()) {
            artworks.put(new JSONObject().put("id", art.id).put("title", art.title)
                    .put("artist", art.artist).put("date", art.date).put("sourceUrl", art.sourceUrl)
                    .put("license", art.license).put("imageUrl", art.imageUrl));
        }
        return new JSONObject().put("words", words).put("artworks", artworks);
    }

    private static JSONObject readCache(AtomicFile file) {
        try (FileInputStream input = file.openRead()) {
            return new JSONObject(readUtf8(input, JSON_LIMIT));
        } catch (IOException | JSONException e) {
            return new JSONObject();
        }
    }

    private static void writeCache(AtomicFile file, JSONObject data) throws IOException {
        byte[] bytes = data.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > JSON_LIMIT) {
            throw new IOException("Catalogue trop volumineux");
        }
        FileOutputStream output = file.startWrite();
        try {
            output.write(bytes);
            file.finishWrite(output);
        } catch (IOException e) {
            file.failWrite(output);
            throw e;
        }
    }

    static String readUtf8(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream memory = new ByteArrayOutputStream();
        CatalogNetwork.copy(input, memory, limit);
        return new String(memory.toByteArray(), StandardCharsets.UTF_8);
    }

    static String field(JSONObject node, String key, int limit) {
        if (node.isNull(key)) {
            return "";
        }
        String value = node.optString(key).trim();
        return value.length() > limit ? value.substring(0, limit).trim() : value;
    }

    static String httpsUrl(String raw) {
        if (raw == null || raw.length() > 2048) {
            return "";
        }
        try {
            URI value = URI.create(raw.trim());
            if ("https".equalsIgnoreCase(value.getScheme()) && value.getHost() != null
                    && value.getUserInfo() == null && value.getFragment() == null) {
                return value.toASCIIString();
            }
        } catch (IllegalArgumentException e) {
            return "";
        }
        return "";
    }

    private static String cacheKey(String id, String address) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((id + "\n" + address).getBytes(StandardCharsets.UTF_8));
            char[] hex = "0123456789abcdef".toCharArray();
            char[] result = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int value = digest[i] & 0xff;
                result[2 * i] = hex[value >>> 4];
                result[2 * i + 1] = hex[value & 15];
            }
            return new String(result) + ".img";
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static final class Entries {
        final Map<String, Word> words = new LinkedHashMap<>();
        final Map<String, Art> arts = new LinkedHashMap<>();
    }

    public static final class Word {
        public final String id;
        public final String term;
        public final String definition;
        public final String kind;
        public final String example;
        public final String sourceUrl;
        public final String attribution;
        public final String license;
        public final String licenseUrl;
        public final boolean adapted;

        Word(String id, String term, String definition, String kind, String example, String sourceUrl,
             String attribution, String license, String licenseUrl, boolean adapted) {
            this.id = id;
            this.term = term;
            this.definition = definition;
            this.kind = kind;
            this.example = example;
            this.sourceUrl = sourceUrl;
            this.attribution = attribution;
            this.license = license;
            this.licenseUrl = licenseUrl;
            this.adapted = adapted;
        }
    }

    public static final class Art {
        public final String id;
        public final String title;
        public final String artist;
        public final String date;
        public final String sourceUrl;
        public final String license;
        final String imageUrl;
        final String assetPath;
        final String cacheKey;

        Art(String id, String title, String artist, String date, String sourceUrl, String license,
            String imageUrl, String assetPath) {
            this.id = id;
            this.title = title;
            this.artist = artist;
            this.date = date;
            this.sourceUrl = sourceUrl;
            this.license = license;
            this.imageUrl = imageUrl;
            this.assetPath = assetPath;
            this.cacheKey = cacheKey(id, imageUrl);
        }
    }

    public static final class Current {
        public final Word word;
        public final Art art;

        Current(Word word, Art art) {
            this.word = word;
            this.art = art;
        }
    }

    public static final class Stats {
        public final int words;
        public final int arts;
        public final int availableArts;
        public final long lastRefresh;

        Stats(int words, int arts, int availableArts, long lastRefresh) {
            this.words = words;
            this.arts = arts;
            this.availableArts = availableArts;
            this.lastRefresh = lastRefresh;
        }
    }
}
