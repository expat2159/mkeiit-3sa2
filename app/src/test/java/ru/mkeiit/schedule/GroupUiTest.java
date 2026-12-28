package ru.mkeiit.schedule;
import android.app.*;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.robolectric.android.controller.ActivityController;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk=31,qualifiers="w320dp-h640dp-mdpi")
public class GroupUiTest {
 static View find(View v,String label){
  if(label.equals(v.getContentDescription()) || (v instanceof TextView && label.equals(((TextView)v).getText().toString())))return v;
  if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){View r=find(g.getChildAt(i),label);if(r!=null)return r;}}
  return null;
 }
 @Test public void light(){exercise("light");}
 @Test public void dark(){exercise("dark");}
 public static class NetworkActivity extends MainActivity {
  final java.util.List<Thread> networkCalls=new java.util.concurrent.CopyOnWriteArrayList<>();
  @Override public Object getSystemService(String service){
   if(CONNECTIVITY_SERVICE.equals(service) && networkCalls!=null)networkCalls.add(Thread.currentThread());
   return super.getSystemService(service);
  }
 }
 @Test @Config(sdk={31,35}) public void singleBackgroundNetworkCheckOnResume()throws Exception{
  Application app=RuntimeEnvironment.getApplication();
  app.getSharedPreferences("updates",0).edit().clear().apply();
  ActivityController<NetworkActivity> ctl=Robolectric.buildActivity(NetworkActivity.class).create().start().visible();
  try{
   NetworkActivity activity=ctl.get();
   Shadows.shadowOf(activity.getSystemService(android.net.ConnectivityManager.class)).clearAllNetworks();
   activity.networkCalls.clear();
   ctl.resume();
   java.lang.reflect.Field queue=MainActivity.class.getDeclaredField("teacherIo");queue.setAccessible(true);
   java.util.concurrent.ExecutorService io=(java.util.concurrent.ExecutorService)queue.get(activity);
   for(int i=0;i<3;i++){
    io.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
   }
   assertEquals(activity.networkCalls.toString(),1,activity.networkCalls.size());
   assertNotSame(Thread.currentThread(),activity.networkCalls.get(0));
   ctl.pause();
   // A second visit with both time windows still fresh needs no network service.
   long now=System.currentTimeMillis();
   app.getSharedPreferences("updates",0).edit().putLong("last_check",now).apply();
   ScheduleStore store=ScheduleStore.get(app);
   Bells.Image image=new Bells.Image();image.bytes=new byte[]{42};image.checked=now;
   store.saveImage(image);
   Repository.Snapshot snapshot=new Repository.Snapshot();snapshot.checked=now;
   Timetable.Week week=new Timetable.Week();week.url="w";
   week.days.put(java.time.LocalDate.now(),new java.util.ArrayList<>());snapshot.weeks.add(week);
   store.saveGroup(GroupSettings.selected(activity),snapshot,true);
   Teachers.State state=ScheduleStore.edit(store.teacher(null));
   state.entries=new java.util.LinkedHashMap<>();state.checked=now;
   Teachers.Entry teacher=new Teachers.Entry();teacher.name="Иванов";teacher.id="cp1.htm";
   state.entries.put(teacher.id,teacher);store.saveCatalogue(state);
   activity.networkCalls.clear();
   ctl.resume();
   for(int i=0;i<3;i++){
    io.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
   }
   assertTrue(activity.networkCalls.toString(),activity.networkCalls.isEmpty());
   ctl.pause();
  }finally{ctl.stop().destroy();ScheduleStore.close();}
 }
 @Test @Config(sdk={31,35}) public void dailyWorkIsScheduledOffTheUiThread()throws Exception{
  Application app=RuntimeEnvironment.getApplication();
  java.util.concurrent.atomic.AtomicReference<Thread> caller=new java.util.concurrent.atomic.AtomicReference<>();
  android.content.Context wrapper=new android.content.ContextWrapper(app){
   @Override public android.content.Context getApplicationContext(){return this;}
   @Override public Object getSystemService(String service){
    if(JOB_SCHEDULER_SERVICE.equals(service))caller.set(Thread.currentThread());
    return super.getSystemService(service);
   }
  };
  android.app.job.JobScheduler scheduler=app.getSystemService(android.app.job.JobScheduler.class);
  scheduler.cancelAll();
  DailyJob.schedule(wrapper).get(5,java.util.concurrent.TimeUnit.SECONDS);
  assertNotNull(caller.get());assertNotSame(Thread.currentThread(),caller.get());
  android.app.job.JobInfo info=scheduler.getPendingJob(302);
  assertNotNull(info);assertTrue(info.isPersisted());assertTrue(info.isPeriodic());
  assertEquals(Repository.DAY,info.getIntervalMillis());
  assertEquals(android.app.job.JobInfo.NETWORK_TYPE_ANY,info.getNetworkType());
  DailyJob.schedule(wrapper).get(5,java.util.concurrent.TimeUnit.SECONDS);
  assertEquals(1,scheduler.getAllPendingJobs().size());
 }
 @Test public void showDownloadFailureOncePerAttempt(){
  android.content.SharedPreferences prefs=RuntimeEnvironment.getApplication().getSharedPreferences("updates",0);
  prefs.edit().putLong("download_id",7).apply();
  assertTrue(AppUpdates.shouldTrack(prefs,7));
  assertTrue(AppUpdates.reportFailure(prefs,7));
  assertFalse(AppUpdates.shouldTrack(prefs,7));
  assertFalse(AppUpdates.reportFailure(prefs,7));
  prefs.edit().putLong("download_id",8).apply();
  assertFalse(AppUpdates.reportFailure(prefs,7));
  assertTrue(AppUpdates.shouldTrack(prefs,8));
  assertTrue(AppUpdates.reportFailure(prefs,8));
 }
 @Test public void offeredDownloadDoesNotPollOnEveryResume(){
  android.content.SharedPreferences prefs=RuntimeEnvironment.getApplication().getSharedPreferences("updates",0);
  prefs.edit().putLong("download_id",11).putLong("offered_id",11).apply();
  assertFalse(AppUpdates.needsQuery(prefs,11,false));
  assertTrue(AppUpdates.needsQuery(prefs,11,true));
  prefs.edit().putBoolean("waiting_permission",true).apply();
  assertTrue(AppUpdates.needsQuery(prefs,11,false));
  prefs.edit().putLong("download_id",12).apply();
  assertFalse(AppUpdates.needsQuery(prefs,11,true));
  assertTrue(AppUpdates.needsQuery(prefs,12,false));
 }
 @Test public void missingIndexCannotEraseOtherGroups(){
  Application app=RuntimeEnvironment.getApplication();
  GroupSettings.saveCatalog(app,new java.util.LinkedHashSet<>(java.util.Arrays.asList("3СА2","2Б1")));
  Repository.Snapshot partial=new Repository.Snapshot();
  partial.groups=new java.util.LinkedHashSet<>(java.util.Arrays.asList("3СА2","1Б1"));
  GroupSettings.saveCatalog(app,partial);
  assertEquals(java.util.Arrays.asList("3СА2","2Б1","1Б1"),GroupSettings.options(app));
  partial.groupsComplete=true;
  GroupSettings.saveCatalog(app,partial);
  assertEquals(java.util.Arrays.asList("3СА2","1Б1"),GroupSettings.options(app));
 }
 void exercise(String theme){
  Application app=RuntimeEnvironment.getApplication();
  AppAppearance.setMode(app,theme);
  String name="2П1,4 очень длинное название учебной группы для проверки";
  GroupSettings.saveCatalog(app,new java.util.LinkedHashSet<>(java.util.Arrays.asList("3СА2",name,"2П1,4")));
  ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
  MainActivity a=ctl.get();
  find(a.getWindow().getDecorView(),"Настройки").performClick();
  View root=ShadowDialog.getLatestDialog().getWindow().getDecorView();
  assertNull(find(root,"Очистить кэш"));
  assertNull(find(root,"Очистить историю"));
  Button b=(Button)find(root,"3СА2");
  assertNotNull(b.getCompoundDrawablesRelative()[2]);
  assertEquals(AppAppearance.colors(a).accent,b.getCurrentTextColor());
  b.performClick();
  ListPopupWindow list=ShadowListPopupWindow.getLatestListPopupWindow();
  assertTrue(list.isShowing());
  assertEquals(name,list.getListView().getItemAtPosition(1));
  list.performItemClick(1);
  assertFalse(list.isShowing());
  assertEquals(name,b.getText().toString());
  View row=(View)b.getParent();
  row.measure(View.MeasureSpec.makeMeasureSpec(256,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,0));
  row.layout(0,0,256,row.getMeasuredHeight());
  assertTrue(b.getRight()<=256);
  assertTrue(b.getLeft()>find(row,"Группа:").getRight());
  assertTrue(b.getLayout().getEllipsisCount(0)>0);
  assertEquals(name,GroupSettings.selected(app));
  ctl.stop().destroy();
  try {
   Class.forName("android.app.QueuedWork").getMethod("waitToFinish").invoke(null);
   java.io.File file=new java.io.File(app.getDataDir(),"shared_prefs/groups.xml");
   String xml=new String(java.nio.file.Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8);
   assertTrue(xml.contains("name=\"selected\">"+name+"<"));
  } catch(Exception e){throw new AssertionError(e);}
  ActivityController<MainActivity> next=Robolectric.buildActivity(MainActivity.class).create();
  assertNotNull(find(next.get().getWindow().getDecorView(),name));
  next.destroy();
 }
}
