package dev.pgrazor;

import android.app.Activity;
import android.app.AlertDialog;
import java.util.function.Consumer;

/** The quick menu's Feeds entry. */
final class FeedChooser {
    private FeedChooser() {}

    static void show(Activity activity, Consumer<java.util.List<PogoFeedData.Entry>> popout) {
        String[] labels = {"Nearby\nPokémon, raids and places from the game, iFlowGo, and City Maps; optional overlay",
                           "LivePokeMap\nRaids and Pokémon near any spot, with raids you can copy into Auto Raid",
                           "PoGoCoordinates\nPokémon search by IV, PvP rank and more; sign in with Discord",
                           "City Maps\nNYC · Sydney · Singapore · Vancouver · London (IV, Bulk CSV & raids; no sign-in)",
                           "iPlateau\nWorld map and Hundo Monitor · sign in with Discord",
                           "Hot raids\nBusy raids worldwide, with PGRazor users' reports; Discord sign-in",
                           "PogoMap.fr\nPokémon in France, with IVs; sign in to list them and add them to Nearby"};
        AlertDialog choose = Theme.builder(Theme.wrap(activity)).setTitle("Feeds")
            .setNegativeButton("Cancel", null).create();
        android.widget.ScrollView scroll = ChoiceList.attachScrollable(choose, labels, which -> {
                if (which == 0) NearbyDialog.show(activity);
                else if (which == 1) LiveFeedDialog.show(activity);
                else if (which == 2) PogoFeedDialog.show(activity, popout);
                else if (which == 3) PogoFeedDialog.showNyc(activity, popout);
                else if (which == 4) IPlateauDialog.show(activity);
                else if (which == 5) HotRaidsDialog.show(activity);
                else LiveFeedDialog.show(activity, PogoMapClient.NAME, new PogoMapFeed(NearbyFeeds.get(activity).pogoMap));
            });
        DialogNavigation.bind(activity, choose, DialogNavigation.Page.FEEDS, scroll, null);
        // The full dialog styling, not just the button colours: it is what gives the window its
        // rounded surface. Without it the chooser opened on the platform's grey dialog background,
        // alone among the map dialogs, which all sit on the app surface.
        choose.setOnShowListener(d -> { Theme.applyPanelMinimumWidth(choose); Theme.chrome(choose); });
        choose.show();
    }
}
