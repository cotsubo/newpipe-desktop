package org.schabi.newpipe.extractor.services.home;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.InfoItemExtractor;
import org.schabi.newpipe.extractor.InfoItemsCollector;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.io.IOException;

/**
 * NewPipe Desktop's door into Home Media's own requests (NewPipe Sync's code, shared as it is):
 * the Mac's player decides for itself what it can play of an item, so it reads the item's files
 * here. This class is only in the Mac engine (backend/), in Home Media's package for the
 * package-private helpers of {@link HomeMediaConfig}.
 */
public final class MacHome {
    private MacHome() {
    }

    /** The signed-in user's id ("" when signed out). */
    public static String userId() {
        return HomeMediaConfig.userId();
    }

    /** One item with its files and their places on the server (Fields=MediaSources,Path). Network. */
    public static JsonObject item(final String id) throws IOException, ExtractionException {
        return HomeMediaConfig.getJson("/Items/" + id + "?userId=" + HomeMediaConfig.userId()
                + "&Fields=MediaSources,Path");
    }

    /** All it takes to play one item: what there is to say about it, and its files. Network. */
    public static JsonObject about(final String id) throws IOException, ExtractionException {
        return HomeStreamExtractor.about(id);
    }

    /**
     * What there is to say about one item ({@link #about}), without the others of its album or
     * series: those are up to 400 items, half a megabyte, and playing it needs none of them.
     */
    public static StreamInfo alone(final StreamingService home, final String url, final JsonObject item)
            throws IOException, ExtractionException {
        return StreamInfo.getInfo(new HomeStreamExtractor(home, home.getStreamLHFactory().fromUrl(url)) {
            @Override
            JsonObject about() {
                return item;
            }

            @Override
            public InfoItemsCollector<? extends InfoItem, ? extends InfoItemExtractor> getRelatedItems() {
                return null;
            }
        });
    }

    /** A GET on the server, signed in, as JSON. Network. */
    public static JsonObject getJson(final String pathAndQuery)
            throws IOException, ExtractionException {
        return HomeMediaConfig.getJson(pathAndQuery);
    }

    /** "1080p" for a 1920×800 movie: Home Media's own way of naming a picture size. */
    public static String label(final int width, final int height) {
        return HomeStreamExtractor.label(width, height);
    }

    /** The Save to Home Media requests waiting for the laptop (npsync-inbox), by id. */
    public static boolean inboxHas(final String id) throws IOException, ExtractionException {
        final JsonObject prefs = HomeMediaConfig.getJson("/DisplayPreferences/npsync-inbox?userId="
                + HomeMediaConfig.userId() + "&client=newpipe-sync");
        final JsonObject custom = prefs.getObject("CustomPrefs");
        if (custom == null) {
            return false;
        }
        try {
            for (final Object o : JsonParser.array().from(custom.getString("requests", "[]"))) {
                if (o instanceof JsonObject && id.equals(((JsonObject) o).getString("id"))) {
                    return true;
                }
            }
        } catch (final JsonParserException e) {
            return false;
        }
        return false;
    }

    /** The network changed: look for the server again at the next request. */
    public static void forgetAddress() {
        HomeMediaConfig.forgetAddress();
    }

    /** The items of a page of the server's answer (never null). */
    public static JsonArray items(final JsonObject page) {
        return HomeMediaConfig.items(page);
    }
}
