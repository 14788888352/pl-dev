"""Execute production MainTask/runOnMainThread/close against a controlled main queue.

The production wait/cleanup bodies are unchanged. A CountDownLatch subclass only
shortens the 90-second wait and lets the test trigger its timeout deterministically.
No real 90-second wait, Gradle, Android runtime or source implementation copy.
"""
from pathlib import Path
import hashlib
import os
import subprocess
import tempfile

from test_voice_panel_lifecycle import JAVA

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/t/mma/hooks/api/media/WeChatVoiceApi.java'
JAVAC = str(Path(JAVA).with_name('javac.exe' if os.name == 'nt' else 'javac'))

FIXTURE = r'''import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.lang.reflect.Method;
import java.nio.file.*;
import java.io.*;
public class VoiceOwnerTest {
interface BooleanTask {boolean run();}
static class Looper {static Object getMainLooper(){return Thread.currentThread();}static Object myLooper(){return null;}}
static class Handler {
 boolean reject;java.util.List<Runnable> queue=new java.util.ArrayList<>();
 synchronized boolean post(Runnable r){if(reject)return false;queue.add(r);return true;}
 synchronized void removeCallbacks(Runnable r){queue.remove(r);}
 synchronized void removeCallbacksAndMessages(Object x){queue.clear();}
 synchronized Runnable poll(){return queue.isEmpty()?null:queue.remove(0);}
 synchronized Runnable peek(){return queue.isEmpty()?null:queue.get(0);}
}
static class CountDownLatch extends java.util.concurrent.CountDownLatch {
 static volatile boolean forceTimeout;
 static java.util.concurrent.CountDownLatch releaseTimeout;
 static AtomicInteger cleanupWaits;
 CountDownLatch(int n){super(n);}
 static void reset(boolean timeout){forceTimeout=timeout;releaseTimeout=new java.util.concurrent.CountDownLatch(1);cleanupWaits=new AtomicInteger();}
 @Override public boolean await(long time,TimeUnit unit)throws InterruptedException {
  if(time==90&&unit==TimeUnit.SECONDS) {
   if(forceTimeout){check(releaseTimeout.await(3,TimeUnit.SECONDS));return false;}
   return super.await(3,TimeUnit.SECONDS);
  }
  return super.await(time,unit);
 }
 @Override public void await()throws InterruptedException {cleanupWaits.incrementAndGet();super.await();}
}
final Handler MAIN_HANDLER=new Handler();final Object playbackLock=new Object();long playbackGeneration;Object playbackPlayer;Object playbackListener;Method voiceInfoValuesMethod;
void stopPlaybackPlayer(Object p){} void log(String s){}
PRODUCTION
static void check(boolean b){if(!b)throw new AssertionError();}
interface Probe {boolean ok();}
static void until(String label,Probe p)throws Exception {
 long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
 while(!p.ok()){if(System.nanoTime()>end)throw new AssertionError("Timeout: "+label);Thread.yield();}
}
static void join(Thread t)throws Exception {t.join(3000);check(!t.isAlive());}
static class Caller {
 final AtomicReference<Boolean> value=new AtomicReference<>();final AtomicReference<Throwable> failure=new AtomicReference<>();
 final AtomicBoolean interrupted=new AtomicBoolean();final java.util.concurrent.CountDownLatch returned=new java.util.concurrent.CountDownLatch(1);
 final Thread thread;
 Caller(VoiceOwnerTest owner,BooleanTask task,File cleanup) {
  thread=new Thread(()->{try{value.set(owner.runOnMainThread(task));}
   catch(Throwable error){failure.set(error);}finally{interrupted.set(Thread.currentThread().isInterrupted());if(cleanup!=null)cleanup.delete();returned.countDown();}});
  thread.setDaemon(true);thread.start();
 }
 void verify(boolean result,boolean wasInterrupted)throws Exception {join(thread);check(failure.get()==null);check(Boolean.valueOf(result).equals(value.get()));check(interrupted.get()==wasInterrupted);}
}
static void queuedCancel(File root,boolean timeout)throws Exception {
 CountDownLatch.reset(timeout);VoiceOwnerTest owner=new VoiceOwnerTest();AtomicInteger calls=new AtomicInteger();
 File owned=new File(root,"queued-"+timeout);Files.writeString(owned.toPath(),"queued source");
 Caller caller=new Caller(owner,()->{calls.incrementAndGet();return true;},owned);
 until("queued task",()->owner.MAIN_HANDLER.peek()!=null);Runnable stale=owner.MAIN_HANDLER.peek();
 if(timeout)CountDownLatch.releaseTimeout.countDown();else caller.thread.interrupt();
 check(caller.returned.await(2,TimeUnit.SECONDS));caller.verify(false,!timeout);
 check(calls.get()==0&&!owned.exists()&&owner.pendingMainTasks.isEmpty()&&owner.MAIN_HANDLER.queue.isEmpty());
 stale.run();check(calls.get()==0);owner.close();
}
static void admittedCancel(File root,boolean timeout)throws Exception {
 CountDownLatch.reset(timeout);VoiceOwnerTest owner=new VoiceOwnerTest();
 java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),consume=new java.util.concurrent.CountDownLatch(1),consumed=new java.util.concurrent.CountDownLatch(1);
 AtomicReference<Throwable> hostFailure=new AtomicReference<>();
 File owned=new File(root,"admitted-"+timeout);Files.writeString(owned.toPath(),"owned selected track");
 Caller caller=new Caller(owner,()->{entered.countDown();try{check(consume.await(3,TimeUnit.SECONDS));check(Files.readString(owned.toPath()).equals("owned selected track"));consumed.countDown();return true;}catch(Exception e){throw new AssertionError(e);}},owned);
 until("main queue",()->owner.MAIN_HANDLER.peek()!=null);Runnable task=owner.MAIN_HANDLER.poll();
 Thread host=new Thread(()->{try{task.run();}catch(Throwable t){hostFailure.set(t);}});host.setDaemon(true);host.start();
 check(entered.await(2,TimeUnit.SECONDS));
 if(timeout)CountDownLatch.releaseTimeout.countDown();else caller.thread.interrupt();
 until("uninterruptible cleanup admission",()->CountDownLatch.cleanupWaits.get()>=1);
 check(caller.returned.getCount()==1&&owned.exists());
 // Repeat interrupts during cleanup; none may let send's finally delete its owned source.
 for(int i=0;i<3;i++) {
  int before=CountDownLatch.cleanupWaits.get();caller.thread.interrupt();
  until("repeated interrupt",()->CountDownLatch.cleanupWaits.get()>before);
  check(caller.returned.getCount()==1&&owned.exists());
 }
 owner.close();check(caller.returned.getCount()==1&&owned.exists());
 consume.countDown();check(consumed.await(2,TimeUnit.SECONDS));join(host);caller.verify(false,true);
 check(hostFailure.get()==null&&!owned.exists()&&owner.pendingMainTasks.isEmpty());
}
public static void main(String[] args)throws Exception {
 File root=new File(args[0]);check(root.mkdirs()||root.isDirectory());
 for(int i=0;i<100;i++) {
  CountDownLatch.reset(false);VoiceOwnerTest owner=new VoiceOwnerTest();AtomicInteger calls=new AtomicInteger();
  Caller caller=new Caller(owner,()->{calls.incrementAndGet();return true;},null);
  until("queued close",()->owner.MAIN_HANDLER.peek()!=null);owner.close();caller.verify(false,false);
  check(calls.get()==0&&owner.pendingMainTasks.isEmpty()&&owner.MAIN_HANDLER.queue.isEmpty());
  check(!owner.runOnMainThread(()->true));owner.close();
 }
 CountDownLatch.reset(false);VoiceOwnerTest rejected=new VoiceOwnerTest();rejected.MAIN_HANDLER.reject=true;
 check(!rejected.runOnMainThread(()->true)&&rejected.pendingMainTasks.isEmpty());
 // Existing admitted-close success contract remains covered.
 CountDownLatch.reset(false);VoiceOwnerTest admitted=new VoiceOwnerTest();
 java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),finish=new java.util.concurrent.CountDownLatch(1);
 Caller caller=new Caller(admitted,()->{entered.countDown();try{check(finish.await(3,TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}return true;},null);
 until("admitted close queue",()->admitted.MAIN_HANDLER.peek()!=null);Thread host=new Thread(admitted.MAIN_HANDLER.poll());host.start();
 check(entered.await(2,TimeUnit.SECONDS));admitted.close();check(caller.returned.getCount()==1);finish.countDown();join(host);caller.verify(true,false);
 queuedCancel(root,false);queuedCancel(root,true);admittedCancel(root,false);admittedCancel(root,true);
 System.out.println("PASS unchanged production voice ownership: 100 close/queue races, reject cleanup, admitted-close success");
 System.out.println("PASS queued interrupt/timeout cancel immediately with zero native calls and harmless stale task");
 System.out.println("PASS admitted interrupt/timeout + repeated interrupts wait for real source consumption; source exists until done; send finally cleans after return; interrupt restored");
}
}
'''


def main():
    before = SOURCE.read_bytes()
    source = before.decode('utf-8')
    a = source.index('    private volatile boolean closed;')
    b = source.index('    private static final int LONG_VOICE',a)
    c = source.index('    private boolean runOnMainThread(')
    d = source.index('    public String resolvePath',c)
    production = (source[a:b]+source[c:d]).replace('    @Override public void close()', '    public void close()')
    assert 'awaitTaskCleanupUninterruptibly' in production
    code = FIXTURE.replace('PRODUCTION',production)
    with tempfile.TemporaryDirectory(prefix='.voice-api-owner-',dir=ROOT) as temporary:
        target = Path(temporary)
        java = target / 'VoiceOwnerTest.java';java.write_text(code,encoding='utf-8')
        subprocess.run([JAVAC,'-encoding','UTF-8','-d',str(target),str(java)],check=True,timeout=30)
        subprocess.run([JAVA,'-cp',str(target),'VoiceOwnerTest',str(target / 'files')],check=True,timeout=20)
    assert SOURCE.read_bytes() == before,'Voice API changed during validation; rerun required'
    print('SHA256 WeChatVoiceApi.java',hashlib.sha256(before).hexdigest())
    print('PASS production bodies unchanged; timeout acceleration only at deterministic latch boundary; no Gradle')


if __name__ == '__main__':
    main()
