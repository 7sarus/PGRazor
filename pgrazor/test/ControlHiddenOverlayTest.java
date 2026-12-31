package dev.pgrazor;

/** "Hide overlay" with production Control and the state each Pad draws its layer from. */
public final class ControlHiddenOverlayTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args) throws Exception {
        Control.setStorageIvMode(3);
        android.app.Activity game=new android.app.Activity();
        Control.attach(game);
        OverlayLayerState first=new OverlayLayerState();
        check(first.shown(),"Overlays start shown");
        Control.setOverlaysHidden(true);
        check(!first.shown(),"Hide applies at once");
        check(Control.storageIvConfig().startsWith("S2|0|"),"Storage IVs off while hidden");

        // Lock the screen or open another app, twice: the Pad is closed and a new one is built on return.
        for(int i=0;i<2;i++){
            Control.suspendForBackground();
            Control.attach(new android.app.Activity());
            OverlayLayerState next=new OverlayLayerState();
            check(next.hidden()&&!next.shown(),"Still hidden after returning to the game");
            next.setPip(true);next.setPip(false);
            check(!next.shown(),"Leaving the mini window does not show hidden overlays");
        }
        check(Control.storageIvConfig().startsWith("S2|0|"),"Storage IVs still off");
        check(Control.storageIvMode()==3,"The saved storage choice is unchanged");

        OverlayLayerState last=new OverlayLayerState();
        Control.setOverlaysHidden(false);
        check(last.shown()&&Control.storageIvConfig().startsWith("S2|3|"),"Showing brings back overlays and storage IVs");
        last.setPip(true);check(!last.shown(),"The mini window hides the layer");
        last.setPip(false);check(last.shown(),"Full screen shows it again");

        // A PvP battle hides the layer only when asked to, and only while the battle host is live.
        java.lang.reflect.Field backend=Control.class.getDeclaredField("backendReady");backend.setAccessible(true);backend.setBoolean(null,true);
        Control.configureQuickSummary(true);Control.setQuickSummaryReady(true,"Ready");Control.setPvpReady(true,"Ready");
        check(Control.pvpAllowed(),"Battle host is live");
        Control.setPvpOptions(16);Control.event("pvp-combat","{\"active\":true}");
        check(last.shown(),"The Counter overlay alone leaves the others shown");
        check(Control.pvpCardShown(),"The card shows from the start of the battle");
        Control.setPvpOptions(32);check(!last.shown()&&!Control.pvpCardShown(),"Hiding the others does not need the Counter overlay");
        backend.setBoolean(null,false);check(last.shown(),"A lost battle host brings them back");
        backend.setBoolean(null,true);Control.event("pvp-combat","{\"active\":false}");
        check(last.shown(),"The end of the battle brings them back");
        System.out.println("PASS hidden overlay: background, mini window, storage IVs, PvP battle");
    }
}
