package org.schabi.newpipe.homemedia;

import android.content.Context;
import android.view.Menu;
import android.view.MenuItem;

import androidx.appcompat.app.AlertDialog;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;

import java.util.List;

/**
 * Home Media's Movies: a Category button (All movies, Kids &amp; family, Action, Comedy…, with how
 * many of each) and a Sort button (A–Z with each series together, Recently added, Year, Rating)
 * in its toolbar. The choice is kept on the phone (HomeMedia) and Movies is loaded again with it
 * (KioskFragment, android/apply.py's edit).
 */
public final class MoviesMenu {
    private static final int MENU_CATEGORY = 0x4d6f7631;   // "Mov1"
    private static final int MENU_SORT = 0x4d6f7632;

    private MoviesMenu() {
    }

    /** Whether this category of this service is Home Media's Movies. */
    public static boolean applies(final int serviceId, final String kioskId) {
        return serviceId == ServiceList.HomeMedia.getServiceId()
                && HomeMediaConfig.KIOSK_MOVIES.equals(kioskId);
    }

    public static void addTo(final Menu menu) {
        menu.add(Menu.NONE, MENU_CATEGORY, Menu.NONE, "Category: "
                        + HomeMediaConfig.movieCategoryLabel(HomeMediaConfig.moviesCategory()))
                .setIcon(R.drawable.ic_filter_list)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, MENU_SORT, Menu.NONE, "Sort: "
                        + HomeMediaConfig.movieSortLabel(HomeMediaConfig.moviesSort()))
                .setIcon(R.drawable.ic_sort)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
    }

    /**
     * A tap on one of the two: asks which, keeps it, and runs {@code reload}. Returns false for
     * other menu items.
     */
    public static boolean onSelected(final Context context, final MenuItem item,
                                     final Runnable reload) {
        if (item.getItemId() == MENU_CATEGORY) {
            chooseCategory(context, reload);
            return true;
        }
        if (item.getItemId() == MENU_SORT) {
            chooseSort(context, reload);
            return true;
        }
        return false;
    }

    /** "Movies", or "Movies · Action" while a category is chosen. */
    public static String title(final int serviceId, final String kioskId, final String name) {
        if (!applies(serviceId, kioskId) || HomeMediaConfig.moviesCategory().isEmpty()) {
            return name;
        }
        return name + " · " + HomeMediaConfig.movieCategoryLabel(
                HomeMediaConfig.moviesCategory());
    }

    private static void chooseCategory(final Context context, final Runnable reload) {
        final List<String[]> categories = HomeMediaConfig.movieCategories();
        if (categories.isEmpty()) {
            new AlertDialog.Builder(context)
                    .setMessage("Movies hasn't loaded yet. Try again in a moment.")
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        final String current = HomeMediaConfig.moviesCategory();
        final String[] labels = new String[categories.size()];
        int checked = 0;
        for (int i = 0; i < labels.length; i++) {
            final String[] c = categories.get(i);
            labels[i] = HomeMediaConfig.movieCategoryLabel(c[0]) + " (" + c[1] + ")";
            if (c[0].equalsIgnoreCase(current)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(context)
                .setTitle("Show")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    HomeMedia.setMoviesView(context.getApplicationContext(),
                            categories.get(which)[0], HomeMediaConfig.moviesSort());
                    reload.run();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void chooseSort(final Context context, final Runnable reload) {
        final String[][] sorts = HomeMediaConfig.movieSorts();
        final String current = HomeMediaConfig.moviesSort();
        final String[] labels = new String[sorts.length];
        int checked = 0;
        for (int i = 0; i < sorts.length; i++) {
            labels[i] = sorts[i][1];
            if (sorts[i][0].equals(current)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(context)
                .setTitle("Sort movies by")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    HomeMedia.setMoviesView(context.getApplicationContext(),
                            HomeMediaConfig.moviesCategory(), sorts[which][0]);
                    reload.run();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
