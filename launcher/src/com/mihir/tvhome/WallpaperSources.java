package com.mihir.tvhome;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.text.Html;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class WallpaperSources {
    enum Source {
        BUILT_IN("Built-in wallpapers"),
        RANDOM("Random (30 minutes)"),
        BING("Bing Highlights"),
        GOOGLE_TV("Google TV screensaver photos"),
        SPOTLIGHT("Windows Spotlight"),
        NASA_EARTH("NASA Earth Observatory"),
        WIKIMEDIA("Wikimedia Commons"),
        HUBBLE("Hubble");

        final String label;

        Source(String label) { this.label = label; }
    }

    static final class Photo {
        final Bitmap bitmap;
        final String credit;
        final String sourcePage;
        final Source randomProvider;

        Photo(Bitmap bitmap, String credit, String sourcePage) {
            this(bitmap, credit, sourcePage, null);
        }

        Photo(Bitmap bitmap, String credit, String sourcePage, Source randomProvider) {
            this.bitmap = bitmap;
            this.credit = credit;
            this.sourcePage = sourcePage;
            this.randomProvider = randomProvider;
        }
    }

    private static final class Feed {
        final List<ImageEntry> photos;
        final long refreshAt;

        Feed(List<ImageEntry> photos, long refreshAt) {
            this.photos = photos;
            this.refreshAt = refreshAt;
        }
    }

    private static final class ImageEntry {
        final String url;
        final String credit;
        final String sourcePage;

        ImageEntry(String url, String credit, String sourcePage) {
            this.url = url;
            this.credit = credit;
            this.sourcePage = sourcePage;
        }
    }

    private static final String BING = "https://www.bing.com";
    private static final String SPOTLIGHT_FEED = "https://fd.api.iris.microsoft.com/v4/api/selection"
            + "?placement=88000820&bcnt=4&country=US&locale=en-US&fmt=json";
    private static final String SPOTLIGHT_IMAGES = "https://res.public.onecdn.static.microsoft/";
    private static final String GOOGLE_ARTICLE_IMAGES =
            "https://storage.googleapis.com/gweb-uniblog-publish-prod/images/";
    private static final String NASA_IMAGES =
            "https://assets.science.nasa.gov/dynamicimage/assets/science/esd/eo/images/";
    private static final String HUBBLE_IMAGES = "https://cdn.esahubble.org/archives/images/wallpaper4/";
    private static final String COMMONS_API = "https://commons.wikimedia.org/w/api.php"
            + "?action=query&format=json&formatversion=2";
    private static final String USER_AGENT = "TvHome/1.0 (https://github.com/Jheenz/tv-home)";
    private static final String[][] NASA_PHOTOS = {
            {"iotd/2026/alpenglow-bathes-himalayan-peaks-in-gold/ISS075-E-267074.jpg",
                    "Himalayan alpenglow · NASA ISS Crew Earth Observations"},
            {"iotd/2026/eyeing-the-richat-structure/richatstructure_oli_20260306.jpg",
                    "Richat Structure · NASA Earth Observatory / Lauren Dauphin"},
            {"iotd/2026/color-off-the-mid-atlantic-coast/eastcoastbloom_amo_20260503.jpg",
                    "Mid-Atlantic coast · NASA Earth Observatory / Michala Garrison"},
            {"imagerecords/37000/37061/bahamas_amo_2009043.jpg",
                    "The Bahamas · NASA / Jeff Schmaltz"},
            {"imagerecords/81000/81109/jervisbay_ali_2013088.jpg",
                    "Jervis Bay · NASA Earth Observatory / Jesse Allen and Robert Simmon"},
            {"imagerecords/153000/153634/lutdesert_tmo_20240420.jpg",
                    "Lut Desert · NASA Earth Observatory / Wanmei Liang"}
    };
    private static final String[][] HUBBLE_PHOTOS = {
            {"potw2514a", "ESA/Hubble & NASA, K. Noll"},
            {"potw2513a", "ESA/Hubble & NASA, D. Thilker"},
            {"potw2516a", "ESA/Hubble & NASA, A. Sarajedini, G. Piotto, M. Libralato"},
            {"heic1501a", "NASA, ESA/Hubble and the Hubble Heritage Team"},
            {"heic0706a", "NASA, ESA"},
            {"heic0817a", "NASA, ESA and Andy Fabian (University of Cambridge, UK)"}
    };
    // These photos were published by Google as examples from the Ambient Mode rotation.
    private static final String[] GOOGLE_CREDITS = {"Jessica Spano", "Connor Quagliana", "Teresa Qin"};
    private static final long FEED_REFRESH_MS = 6 * 60 * 60 * 1000L;
    private final Map<Source, Feed> feeds = new EnumMap<>(Source.class);
    private final Map<Source, Integer> randomPhotoIndexes = new EnumMap<>(Source.class);
    private final List<Source> randomSources = new ArrayList<>();
    private Source lastRandomSource;

    // Called by the launcher's wallpaper worker.
    Photo loadOnline(Source source, int index) throws IOException, JSONException {
        if (source == Source.RANDOM) return loadRandom();
        if (source == Source.GOOGLE_TV) {
            int pick = index % GOOGLE_CREDITS.length;
            return loadImage(GOOGLE_ARTICLE_IMAGES + "Inline_" + (pick + 1) + ".width-2000.format-webp.webp",
                    "Google TV Ambient Mode · " + GOOGLE_CREDITS[pick]);
        }
        if (source == Source.NASA_EARTH) {
            String[] photo = NASA_PHOTOS[index % NASA_PHOTOS.length];
            return loadImage(NASA_IMAGES + photo[0] + "?w=1920&h=1440&fit=clip", photo[1]);
        }
        if (source == Source.HUBBLE) {
            String[] photo = HUBBLE_PHOTOS[index % HUBBLE_PHOTOS.length];
            return loadImage(HUBBLE_IMAGES + photo[0] + ".jpg", photo[1],
                    "https://esahubble.org/images/" + photo[0] + "/");
        }

        List<ImageEntry> photos = refreshFeed(source);
        ImageEntry photo = photos.get(index % photos.size());
        return loadImage(photo.url, photo.credit, photo.sourcePage);
    }

    private Photo loadRandom() throws IOException {
        for (int attempt = 0; attempt < 3 && !Thread.currentThread().isInterrupted(); attempt++) {
            if (randomSources.isEmpty()) {
                randomSources.addAll(Arrays.asList(Source.BING, Source.GOOGLE_TV, Source.SPOTLIGHT,
                        Source.NASA_EARTH, Source.WIKIMEDIA, Source.HUBBLE));
                Collections.shuffle(randomSources);
                if (randomSources.get(0) == lastRandomSource) Collections.swap(randomSources, 0, 1);
            }
            Source source = randomSources.remove(0);
            if (source == lastRandomSource) continue;
            int index = randomPhotoIndexes.getOrDefault(source, 0);
            try {
                Photo photo = loadOnline(source, index);
                randomPhotoIndexes.put(source, index + 1);
                lastRandomSource = source;
                return new Photo(photo.bitmap, photo.credit, photo.sourcePage, source);
            } catch (IOException | JSONException ignored) { }
        }
        throw new IOException("No online wallpaper available");
    }

    private List<ImageEntry> refreshFeed(Source source) throws IOException, JSONException {
        long now = SystemClock.elapsedRealtime();
        Feed cached = feeds.get(source);
        if (cached != null && now < cached.refreshAt) return cached.photos;
        try {
            List<ImageEntry> photos;
            switch (source) {
                case BING: photos = loadBingFeed(); break;
                case SPOTLIGHT: photos = loadSpotlightFeed(); break;
                case WIKIMEDIA: photos = loadCommonsFeed(); break;
                default: throw new IOException("Unknown wallpaper feed");
            }
            if (photos.isEmpty()) throw new IOException("No wallpapers available for " + source.label);
            feeds.put(source, new Feed(photos, now + FEED_REFRESH_MS));
            return photos;
        } catch (IOException | JSONException e) {
            if (cached == null) throw e;
            return cached.photos;
        }
    }

    private static List<ImageEntry> loadBingFeed() throws IOException, JSONException {
        JSONArray items = readFeed(BING + "/HPImageArchive.aspx?format=js&idx=0&n=8&mkt=en-US").getJSONArray("images");
        List<ImageEntry> photos = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            String path = item.optString("url");
            if (item.optBoolean("wp") && path.startsWith("/th?id=")) {
                photos.add(new ImageEntry(BING + path, item.optString("copyright", "Bing Wallpaper"), null));
            }
        }
        return photos;
    }

    private static List<ImageEntry> loadSpotlightFeed() throws IOException, JSONException {
        JSONArray items = readFeed(SPOTLIGHT_FEED).getJSONObject("batchrsp").getJSONArray("items");
        List<ImageEntry> photos = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject wrapper = items.optJSONObject(i);
            if (wrapper == null) continue;
            JSONObject ad;
            try {
                ad = new JSONObject(wrapper.optString("item")).optJSONObject("ad");
            } catch (JSONException ignored) {
                continue;
            }
            JSONObject image = ad == null ? null : ad.optJSONObject("landscapeImage");
            if (image == null) continue;
            String url = image.optString("asset");
            if (!url.startsWith(SPOTLIGHT_IMAGES)) continue;
            String credit = ad.optString("copyright");
            photos.add(new ImageEntry(url, credit.isEmpty() ? "Windows Spotlight" : "Windows Spotlight · " + credit, null));
        }
        return photos;
    }

    private static List<ImageEntry> loadCommonsFeed() throws IOException, JSONException {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        List<String> titles = new ArrayList<>();
        for (int day = 0; day < 10; day++) titles.add("Template:Potd/" + today.minusDays(day));
        JSONArray pages = commonsPages("&prop=images&imlimit=50", titles);
        Map<String, JSONArray> filesByDay = new HashMap<>();
        for (int i = 0; i < pages.length(); i++) {
            JSONObject page = pages.getJSONObject(i);
            filesByDay.put(page.optString("title"), page.optJSONArray("images"));
        }
        Set<String> files = new LinkedHashSet<>();
        for (String title : titles) {
            JSONArray images = filesByDay.get(title);
            if (images == null) continue;
            for (int i = 0; i < images.length(); i++) {
                String file = images.getJSONObject(i).optString("title");
                if (file.matches("(?i)^File:.*\\.jpe?g$")) files.add(file);
            }
        }
        if (files.isEmpty()) return Collections.emptyList();

        JSONArray imagePages = commonsPages("&prop=imageinfo&iiprop=url%7Csize%7Cextmetadata&iiurlwidth=1920"
                + "&iiextmetadatafilter=Artist%7CAttribution%7CLicenseShortName", new ArrayList<>(files));
        Map<String, ImageEntry> byTitle = new HashMap<>();
        for (int i = 0; i < imagePages.length(); i++) {
            JSONObject page = imagePages.getJSONObject(i);
            JSONArray info = page.optJSONArray("imageinfo");
            if (info == null || info.length() == 0) continue;
            JSONObject photo = info.getJSONObject(0);
            if (photo.optInt("width") < 1280 || photo.optInt("width") <= photo.optInt("height")) continue;
            String url = photo.optString("thumburl");
            String sourcePage = photo.optString("descriptionurl");
            if (!(url.startsWith("https://thumb.wikimedia.org/") || url.startsWith("https://upload.wikimedia.org/"))
                    || !sourcePage.startsWith("https://commons.wikimedia.org/")) continue;
            JSONObject meta = photo.optJSONObject("extmetadata");
            String license = commonsCredit(meta, "LicenseShortName");
            String artist = commonsCredit(meta, "Attribution");
            if (artist.isEmpty()) artist = commonsCredit(meta, "Artist");
            if (license.isEmpty() || artist.isEmpty()) continue;
            byTitle.put(page.optString("title"), new ImageEntry(url, artist + " · " + license, sourcePage));
        }
        List<ImageEntry> photos = new ArrayList<>();
        for (String file : files) {
            ImageEntry photo = byTitle.get(file);
            if (photo != null) photos.add(photo);
        }
        return photos;
    }

    private static JSONArray commonsPages(String parameters, List<String> titles) throws IOException, JSONException {
        String encoded = URLEncoder.encode(String.join("|", titles), "UTF-8");
        return readFeed(COMMONS_API + parameters + "&titles=" + encoded).getJSONObject("query").getJSONArray("pages");
    }

    private static String commonsCredit(JSONObject meta, String key) {
        JSONObject field = meta == null ? null : meta.optJSONObject(key);
        return field == null ? "" : Html.fromHtml(field.optString("value"), Html.FROM_HTML_MODE_COMPACT)
                .toString().replaceAll("\\s+", " ").trim();
    }

    private static JSONObject readFeed(String url) throws IOException, JSONException {
        byte[] response = download(url, 128 * 1024);
        return new JSONObject(new String(response, StandardCharsets.UTF_8));
    }

    private static Photo loadImage(String url, String credit) throws IOException {
        return loadImage(url, credit, null);
    }

    private static Photo loadImage(String url, String credit, String sourcePage) throws IOException {
        byte[] bytes = download(url, 8 * 1024 * 1024);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("Invalid wallpaper image");
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 2560) {
            options.inSampleSize *= 2;
        }
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null) throw new IOException("Unable to decode wallpaper image");
        return new Photo(bitmap, credit, sourcePage);
    }

    private static byte[] download(String url, int limit) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(6000);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setRequestProperty("User-Agent", USER_AGENT);
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK || connection.getContentLength() > limit) {
                throw new IOException("Wallpaper download unavailable");
            }
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int size;
                while ((size = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted() || output.size() + size > limit) {
                        throw new IOException("Wallpaper download interrupted or too large");
                    }
                    output.write(buffer, 0, size);
                }
                return output.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }
}
