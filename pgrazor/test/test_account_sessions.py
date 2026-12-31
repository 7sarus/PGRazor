from pathlib import Path
import subprocess
import tempfile
import unittest
from test_control_java import java_tools
ROOT=Path(__file__).resolve().parents[1]
RECOVER_STUBS={
    'android/content/Context.java':"""package android.content;
import java.io.File;
public class Context { public static final int MODE_PRIVATE=0; private final File root;
public Context(File root){this.root=root;getFilesDir().mkdirs();getNoBackupFilesDir().mkdirs();}
public File getFilesDir(){return new File(root,"files");} public File getNoBackupFilesDir(){return new File(root,"no_backup");}
public String getPackageName(){return "example.game";}
public ApplicationInfo getApplicationInfo(){ApplicationInfo i=new ApplicationInfo();i.dataDir=root.getPath();return i;}
private final java.util.Map<String,String> prefs=new java.util.HashMap<>();
public SharedPreferences getSharedPreferences(String n,int m){return new SharedPreferences(prefs);}}""",
    'android/content/ApplicationInfo.java':'package android.content; public class ApplicationInfo {public String dataDir;}',
    'android/content/SharedPreferences.java':"""package android.content;
public class SharedPreferences { final java.util.Map<String,String> map; SharedPreferences(java.util.Map<String,String> m){map=m;}
public String getString(String k,String d){return map.getOrDefault(k,d);} public SharedPreferences edit(){return this;}
public SharedPreferences putString(String k,String v){map.put(k,v);return this;} public SharedPreferences remove(String k){map.remove(k);return this;}
public boolean commit(){return true;} public void apply(){}}""",
    'android/app/Activity.java':'package android.app; public class Activity {}',
    'android/widget/Toast.java':"""package android.widget; public class Toast {public static final int LENGTH_LONG=1;
public static Toast makeText(android.app.Activity a,String t,int l){return new Toast();} public void show(){}}""",
    'android/os/SystemClock.java':'package android.os; public class SystemClock {public static long elapsedRealtime(){return System.nanoTime()/1000000;}}',
    'dev/pgrazor/Control.java':'package dev.pgrazor; class Control {static android.content.Context app; static android.content.Context application(){return app;}}',
    'dev/pgrazor/PgAssets.java':'package dev.pgrazor; class PgAssets {static boolean rooted(){return true;}}',
    'dev/pgrazor/PtcLogins.java':'package dev.pgrazor; class PtcLogins {static boolean holds(byte[] b,String id){return false;}}',
    'dev/pgrazor/AccountProfileData.java':'package dev.pgrazor; class AccountProfileData {static void delete(AccountProfileStore s,java.io.File a,java.io.File b,String id){}}',
    'dev/pgrazor/AccountSessionVault.java':"""package dev.pgrazor;
import java.io.*; import java.nio.file.Files;
class AccountSessionVault { static final String PTC_ID="ptc-logins"; static String unreadable=""; private final File dir;
AccountSessionVault(android.content.Context c){dir=new File(c.getNoBackupFilesDir(),"pgrazor-account-sessions-v1");dir.mkdirs();}
private File file(String id){return new File(dir,id+".bin");}
byte[] read(String id)throws IOException{if(id.equals(unreadable))throw new IOException("Could not decrypt the session.");File f=file(id);return f.exists()?Files.readAllBytes(f.toPath()):null;}
void save(String id,byte[] b)throws IOException{Files.write(file(id).toPath(),b);}
void delete(String id)throws IOException{Files.deleteIfExists(file(id).toPath());} void quarantineJournal(){} void reject(String id)throws IOException{delete(id);}}""",
}
class AccountSessionTests(unittest.TestCase):
    def test_failed_rooted_switch_does_not_stick(self):
        compiler,runtime=java_tools()
        with tempfile.TemporaryDirectory(prefix='pgrazor-session-recover-') as folder:
            work=Path(folder)
            sources=[ROOT/'src/dev/pgrazor'/(name+'.java') for name in ('AccountProfileStore','AccountSessionTransaction','AccountSessions')]
            sources.append(ROOT/'test/AccountSessionsRecoverTest.java')
            for name,text in RECOVER_STUBS.items():
                path=work/'stubs'/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_text(text,encoding='utf-8');sources.append(path)
            result=subprocess.run([str(compiler),'-encoding','UTF-8','-d',str(work/'classes'),*map(str,sources)],capture_output=True,text=True)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            result=subprocess.run([str(runtime),'-cp',str(work/'classes'),'dev.pgrazor.AccountSessionsRecoverTest',str(work/'data')],capture_output=True,text=True)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            self.assertIn('PASS:',result.stdout)
    def test_inactive_profile_deletion(self):
        compiler,runtime=java_tools()
        with tempfile.TemporaryDirectory(prefix='pgrazor-profile-delete-') as folder:
            work=Path(folder)
            sources=[ROOT/'src/dev/pgrazor/AccountProfileStore.java',ROOT/'src/dev/pgrazor/AccountProfileData.java',ROOT/'test/AccountProfileDataTest.java']
            result=subprocess.run([str(compiler),'-encoding','UTF-8','-d',str(work/'classes'),*map(str,sources)],capture_output=True,text=True)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            result=subprocess.run([str(runtime),'-cp',str(work/'classes'),'dev.pgrazor.AccountProfileDataTest',str(work/'data')],capture_output=True,text=True)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            self.assertIn('PASS:',result.stdout)
    def test_roundtrip_and_recovery(self):
        compiler,runtime=java_tools()
        with tempfile.TemporaryDirectory(prefix='pgrazor-session-test-') as folder:
            work=Path(folder)
            sources=[ROOT/'src/dev/pgrazor/AccountProfileStore.java',ROOT/'src/dev/pgrazor/AccountSessionTransaction.java',ROOT/'test/AccountSessionTransactionTest.java']
            result=subprocess.run([str(compiler),'-encoding','UTF-8','-d',str(work/'classes'),*map(str,sources)],capture_output=True,text=True)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            result=subprocess.run([str(runtime),'-cp',str(work/'classes'),'dev.pgrazor.AccountSessionTransactionTest',str(work/'data')],capture_output=True,text=True)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            self.assertIn('PASS:',result.stdout)
