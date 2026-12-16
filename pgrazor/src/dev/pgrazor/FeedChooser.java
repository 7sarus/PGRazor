package dev.pgrazor;

import android.app.Activity;
import android.app.AlertDialog;
import java.util.function.Consumer;

/** The quick menu's Feeds entry. */
final class FeedChooser {
    private FeedChooser() {}

    static void show(Activity activity) {
        show(activity, null);
    }

    static void show(Activity activity, Consumer<java.util.List<PogoFeedData.Entry>> popout) {
        String[] labels = {"Nearby\nPokémon, raids and places from the game, iFlowGo, and NYCPokeMap; optional overlay",
                           "PoGoCoordinates\nPokémon search by IV, PvP rank and more; sign in with Discord",
                           "NYCPokeMap\nNYC live spawns and raids by IV or bulk CSV; no sign-in required"};
        AlertDialog choose = ChoiceList.attach(new AlertDialog.Builder(MapTheme.wrap(activity)).setTitle("Feeds")
            .setNegativeButton("Cancel", null).create(), labels, which -> {
                if (which == 0) NearbyDialog.show(activity);
                else if (which == 1) PogoFeedDialog.show(activity, popout);
                else if (which == 2) PogoFeedDialog.showNyc(activity, popout);
            });
        DialogLifecycle.bind(activity, choose, null);
        choose.setOnShowListener(d -> MapTheme.styleButtons(choose));
        choose.show();
    }
}
