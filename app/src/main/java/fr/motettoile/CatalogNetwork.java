package fr.motettoile;

import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

final class CatalogNetwork {
    private static final String TAG = "MotEtToileCatalog";
    private static final String MET_BASE = "https://collectionapi.metmuseum.org/public/collection/";
    private static final String CMA_PAINTINGS = "https://openaccess-api.clevelandart.org/api/artworks/"
            + "?cc0&has_image=1&type=Painting&limit=24";
    private static final int TIMEOUT = 5000;
    private static final int CMA_PAGE_SIZE = 24;
    private static final int CMA_PAGE_LIMIT = 2 * 1024 * 1024;
    private static final int MET_LIST_LIMIT = 128 * 1024;
    private static final int MET_OBJECT_LIMIT = 256 * 1024;
    private static final int MET_BATCH_SIZE = 8;

    private CatalogNetwork() {}

    static JSONObject object(String address, int limit) throws IOException, JSONException {
        HttpURLConnection connection = connect(address, "application/json", limit);
        try (InputStream input = connection.getInputStream()) {
            return new JSONObject(Catalog.readUtf8(input, limit));
        } finally {
            connection.disconnect();
        }
    }

    static void downloadImage(String address, File destination, int limit) throws IOException {
        HttpURLConnection connection = connect(address, "image/*", limit);
        try (InputStream input = connection.getInputStream();
             OutputStream output = new FileOutputStream(destination)) {
            copy(input, output, limit);
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection connect(String address, String accept, int limit) throws IOException {
        String target = Catalog.httpsUrl(address);
        for (int attempt = 0; attempt < 4 && !target.isEmpty(); attempt++) {
            HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(TIMEOUT);
            connection.setReadTimeout(TIMEOUT);
            connection.setRequestProperty("Accept", accept);
            connection.setRequestProperty("User-Agent", "MotEtToile/1.0 Android");
            try {
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    connection.disconnect();
                    if (location == null) {
                        break;
                    }
                    target = Catalog.httpsUrl(URI.create(target).resolve(location).toString());
                } else if (status == HttpURLConnection.HTTP_OK) {
                    String length = connection.getHeaderField("Content-Length");
                    if (length != null && Long.parseLong(length) > limit) {
                        throw new IOException("Réponse trop volumineuse");
                    }
                    return connection;
                } else {
                    throw new HttpStatusException(status);
                }
            } catch (IllegalArgumentException e) {
                connection.disconnect();
                throw new IOException("Réponse HTTP invalide", e);
            } catch (IOException e) {
                connection.disconnect();
                throw e;
            }
        }
        throw new IOException("Adresse HTTPS inaccessible");
    }

    static void copy(InputStream input, OutputStream output, int limit) throws IOException {
        byte[] buffer = new byte[8192];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > limit) {
                throw new IOException("Réponse trop volumineuse");
            }
            output.write(buffer, 0, count);
        }
    }

    static ClevelandPage clevelandPaintings(int requestedPage) throws IOException, JSONException {
        int page = Math.max(0, Math.min(requestedPage, 1000));
        JSONObject document = object(CMA_PAINTINGS + "&skip=" + (page * CMA_PAGE_SIZE), CMA_PAGE_LIMIT);
        JSONArray data = document.getJSONArray("data");
        int total = document.getJSONObject("info").getInt("total");
        List<Catalog.Art> paintings = new ArrayList<>();
        for (int i = 0; i < data.length(); i++) {
            JSONObject node = data.optJSONObject(i);
            if (node == null || !"CC0".equals(node.optString("share_license_status"))
                    || !"Painting".equals(node.optString("type"))) {
                continue;
            }
            int id = node.optInt("id");
            String title = Catalog.field(node, "title", 240);
            String source = Catalog.httpsUrl(node.optString("url"));
            JSONObject images = node.optJSONObject("images");
            JSONObject web = images == null ? null : images.optJSONObject("web");
            String image = web == null ? "" : Catalog.httpsUrl(web.optString("url"));
            if (id <= 0 || title.isEmpty() || source.isEmpty() || image.isEmpty()) {
                continue;
            }
            JSONArray creators = node.optJSONArray("creators");
            JSONObject creator = creators == null ? null : creators.optJSONObject(0);
            String artist = creator == null ? "" : Catalog.field(creator, "description", 160);
            int biographicalDetails = artist.indexOf(" (");
            if (biographicalDetails > 0) {
                artist = artist.substring(0, biographicalDetails);
            }
            paintings.add(new Catalog.Art("cma-" + id, title, artist,
                    Catalog.field(node, "creation_date", 100), source, "CC0", image, ""));
        }
        int nextPage = (page + 1) * CMA_PAGE_SIZE < total && data.length() > 0 ? page + 1 : 0;
        return new ClevelandPage(paintings, nextPage);
    }

    static List<Catalog.Art> metPaintings(int round, Predicate<String> alreadyKnown, BooleanSupplier canDownload)
            throws IOException, JSONException {
        JSONArray objectIds = object(MET_BASE + "v1/objects?departmentIds=11", MET_LIST_LIMIT)
                .getJSONArray("objectIDs");
        List<Integer> ids = new ArrayList<>(objectIds.length());
        for (int i = 0; i < objectIds.length(); i++) {
            int id = objectIds.optInt(i);
            if (id > 0) {
                ids.add(id);
            }
        }
        List<Catalog.Art> paintings = new ArrayList<>();
        if (ids.isEmpty()) {
            return paintings;
        }
        Collections.sort(ids);
        int start = (int) Math.floorMod((long) round * MET_BATCH_SIZE, (long) ids.size());
        long deadline = SystemClock.elapsedRealtime() + 35_000L;
        for (int i = 0; i < Math.min(ids.size(), MET_BATCH_SIZE); i++) {
            if (SystemClock.elapsedRealtime() >= deadline || !canDownload.getAsBoolean()) {
                break;
            }
            int id = ids.get((start + i) % ids.size());
            if (alreadyKnown.test("met-" + id)) {
                continue;
            }
            try {
                JSONObject node = object(MET_BASE + "v1/objects/" + id, MET_OBJECT_LIMIT);
                Catalog.Art art = metArtwork(id, node);
                if (art != null) {
                    paintings.add(art);
                }
            } catch (HttpStatusException e) {
                if (e.status == 403 || e.status == 429 || e.status >= 500) {
                    if (paintings.isEmpty()) {
                        throw e;
                    }
                    break;
                }
            } catch (IOException | JSONException e) {
                Log.d(TAG, "Notice du Met indisponible", e);
            }
        }
        return paintings;
    }

    static Catalog.Art metArtwork(int id, JSONObject node) {
        String objectName = node.optString("objectName");
        String classification = node.optString("classification");
        if (!node.optBoolean("isPublicDomain") || node.optInt("objectID") != id
                || !("Painting".equalsIgnoreCase(objectName) || "Paintings".equalsIgnoreCase(classification))) {
            return null;
        }
        String title = Catalog.field(node, "title", 240);
        String source = Catalog.httpsUrl(node.optString("objectURL"));
        String image = Catalog.httpsUrl(node.optString("primaryImageSmall"));
        if (image.isEmpty()) {
            image = Catalog.httpsUrl(node.optString("primaryImage"));
        }
        if (title.isEmpty() || source.isEmpty() || image.isEmpty()) {
            return null;
        }
        return new Catalog.Art("met-" + id, title, Catalog.field(node, "artistDisplayName", 160),
                Catalog.field(node, "objectDate", 100), source, "CC0", image, "");
    }

    static final class ClevelandPage {
        final List<Catalog.Art> art;
        final int nextPage;

        ClevelandPage(List<Catalog.Art> art, int nextPage) {
            this.art = art;
            this.nextPage = nextPage;
        }
    }

    private static final class HttpStatusException extends IOException {
        final int status;

        HttpStatusException(int status) {
            super("HTTP " + status);
            this.status = status;
        }
    }
}
