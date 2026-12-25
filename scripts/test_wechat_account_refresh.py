"""Compile the complete production account API and verify explicit DB reconfirmation.

Only Android, the database query boundary and reflection are controlled doubles.
No Gradle, host process, phone access, credentials or external traffic is used.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/t/mma/hooks/api/contact/WeChatAccountApi.java'
JAVA = os.environ.get('VOICE_TEST_JAVA') or shutil.which('java') or 'java'
JAVAC = str(Path(JAVA).with_name('javac.exe' if os.name == 'nt' else 'javac'))
FIXTURES = {
    'android/content/Context.java': '''package android.content;
public class Context {
 public static final int MODE_MULTI_PROCESS=4;
 public Object getSharedPreferences(String name,int mode){return new Object();}
}
''',
    'android/text/TextUtils.java': '''package android.text;
public class TextUtils {public static boolean isEmpty(CharSequence value){return value==null||value.length()==0;}}
''',
    't/mma/utils/KavaReflector.java': '''package t.mma.utils;
public class KavaReflector {
 public static int preferenceReads;
 public static Class<?> loadClass(String name,ClassLoader loader){return null;}
 public static Object invokeStaticMethod(Class<?> owner,String name,Object... args){return null;}
 public static Object invokeMethod(Object owner,String name,Object... args){preferenceReads++;return "wxid_from_preferences";}
}
''',
    't/mma/hooks/api/runtime/WeChatDatabaseApi.java': '''package t.mma.hooks.api.runtime;
public class WeChatDatabaseApi {
 public String value="wxid_A";public boolean failure;public int reads;
 public boolean isAvailable(){return true;}
 public String queryFirstString(String sql,String[] args,String column){
  reads++;if(failure)throw new IllegalStateException("fixture query failure");
  if(!sql.equals("SELECT value FROM userinfo WHERE id=?")||!args[0].equals("2")||!column.equals("value"))throw new AssertionError(sql);
  return value;
 }
}
''',
    'AccountRefreshTest.java': '''import android.content.Context;
import t.mma.hooks.api.contact.WeChatAccountApi;
import t.mma.hooks.api.runtime.WeChatDatabaseApi;
import t.mma.utils.KavaReflector;
public class AccountRefreshTest {
 static void expect(boolean value){if(!value)throw new AssertionError();}
 public static void main(String[] args){
  WeChatDatabaseApi db=new WeChatDatabaseApi();
  WeChatAccountApi api=new WeChatAccountApi(new Context(),AccountRefreshTest.class.getClassLoader(),db,message->{});
  expect(api.selfWxId().equals("wxid_A")&&db.reads==1);
  db.value="wxid_B";
  for(int i=0;i<100;i++)expect(api.selfWxId().equals("wxid_A"));
  expect(db.reads==1); // Normal playback ticks keep the established cached behavior.
  expect(api.refreshSelfWxId().equals("wxid_B")&&db.reads==2);
  expect(api.selfWxId().equals("wxid_B")&&db.reads==2);
  db.value="";expect(api.refreshSelfWxId().isEmpty());
  expect(api.selfWxId().equals("wxid_B"));
  db.failure=true;expect(api.refreshSelfWxId().isEmpty());
  expect(api.selfWxId().equals("wxid_B"));
  expect(KavaReflector.preferenceReads==0); // Empty/error never reconfirms from last-login preferences.
  db.failure=false;db.value="wxid_C";expect(api.refreshSelfWxId().equals("wxid_C"));
  expect(api.selfWxId().equals("wxid_C"));
  WeChatAccountApi absent=new WeChatAccountApi(new Context(),AccountRefreshTest.class.getClassLoader(),null,message->{});
  expect(absent.refreshSelfWxId().isEmpty()&&KavaReflector.preferenceReads==0);
  System.out.println("PASS whole production account API: old cache stable until explicit DB confirmation, confirmed identity refresh, empty/query-error/no-DB rejection without preference fallback");
 }
}
''',
}


def main():
    before = SOURCE.read_bytes()
    with tempfile.TemporaryDirectory(prefix='.account-refresh-', dir=ROOT) as directory:
        target = Path(directory)
        sources = [SOURCE]
        for name, text in FIXTURES.items():
            path = target / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding='utf-8')
            sources.append(path)
        subprocess.run([JAVAC, '-encoding', 'UTF-8', '-d', str(target), *map(str, sources)],
                       check=True, timeout=45)
        subprocess.run([JAVA, '-cp', str(target), 'AccountRefreshTest'], check=True, timeout=15)
    assert SOURCE.read_bytes() == before, 'Production source changed while testing; rerun required'


if __name__ == '__main__':
    main()
