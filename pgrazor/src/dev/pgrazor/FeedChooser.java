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
        String[] labels = {"Nearby\nPokémon, raids and places from the game, iFlowGo, and City Maps; optional overlay",
                           "PoGoCoordinates\nPokémon search by IV, PvP rank and more; sign in with Discord",
                           "City Maps\nNYC · Sydney · Singapore · Vancouver · London (IV, Bulk CSV & raids; no sign-in)"};
        AlertDialog choose = ChoiceList.attach(Theme.builder(Theme.wrap(activity)).setTitle("Feeds")
            .setNegativeButton("Cancel", null).create(), labels, which -> {
                if (which == 0) NearbyDialog.show(activity);
                else if (which == 1) PogoFeedDialog.show(activity, popout);
                else if (which == 2) PogoFeedDialog.showNyc(activity, popout);
            });
        DialogLifecycle.bind(activity, choose, null);
        // The full dialog styling, not just the button colours: it is what gives the window its
        // rounded surface. Without it the chooser opened on the platform's grey dialog background,
        // alone among the map dialogs, which all sit on the app surface.
        choose.setOnShowListener(d -> { Theme.applyPanelMinimumWidth(choose); Theme.chrome(choose); });
        choose.show();
    }
}
