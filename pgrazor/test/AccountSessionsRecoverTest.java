package dev.pgrazor;

import android.content.Context;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** A rooted cold start with a queued switch: it is applied, or dropped with a notice, but never sticks. */
public final class AccountSessionsRecoverTest {
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static File files, prefs, secrets;

    static void login(String marker) throws Exception {
        Files.write(prefs.toPath(), ("<map><string name=\"" + AccountSessionTransaction.PROVIDER + "\">" + marker + "</string></map>").getBytes(StandardCharsets.UTF_8));
        secrets.mkdirs();
        for (String key : AccountSessionTransaction.SECRETS) Files.write(new File(secrets, Integer.toString(key.hashCode())).toPath(), marker.getBytes(StandardCharsets.UTF_8));
    }
    static String live() throws Exception { return new String(Files.readAllBytes(prefs.toPath()), StandardCharsets.UTF_8); }
    static AccountProfileStore store() throws Exception { return new AccountProfileStore(files); }

    static void dropped(Context context, String selected, String why) throws Exception {
        String before = live();
        check(AccountSessions.recover(context), why + ": startup continues");
        check(store().pendingId().isEmpty(), why + ": switch no longer queued");
        check(store().selected().id.equals(selected), why + ": account unchanged");
        check(before.equals(live()), why + ": live sign-in untouched");
        check(AccountSessions.takeNotice().contains("Could not switch"), why + ": user is told");
        check(AccountSessions.recover(context) && AccountSessions.takeNotice().isEmpty(), why + ": next launch is normal");
    }

    public static void main(String[] args) throws Exception {
        Context context = new Context(new File(args[0]));
        Control.app = context;
        files = context.getFilesDir();
        File shared = new File(context.getApplicationInfo().dataDir, "shared_prefs");
        shared.mkdirs();
        prefs = new File(shared, context.getPackageName() + ".v2.playerprefs.xml");
        secrets = new File(files, "nia-client-secrets-manager");
        AccountProfileStore store = store();
        store.observeIdentity("synthetic-A", "A");
        String a = store.selected().id, b = store.add("B").id;

        login("A");
        store.prepareSwitch(b);
        AccountSessionVault.unreadable = b;
        dropped(context, a, "unreadable target");

        AccountSessionVault.unreadable = "";
        Files.delete(new File(secrets, Integer.toString(AccountSessionTransaction.SECRETS[0].hashCode())).toPath());
        store().prepareSwitch(b);
        dropped(context, a, "signed-out account");

        login("A");
        store().prepareSwitch(b);
        check(AccountSessions.recover(context) && store().selected().id.equals(b), "healthy switch is applied");
        check(!live().contains(AccountSessionTransaction.PROVIDER), "new account starts signed out");
        check(AccountSessions.takeNotice().isEmpty(), "healthy switch shows no notice");
        System.out.println("PASS: failed rooted switch is dropped with a notice");
    }
}
