package ru.mkeiit.schedule;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

/** Keep Android image decoding and SQLite real. Only the HTTP transport uses saved pages. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@Config(sdk={31,35})
public class OfflineRefreshTest {
    private static final String[] WEEKS={"19.10.26-24.10.26","26.10.26-31.10.26"};
    private static final String TEACHER="cp19.htm",BELLS="https://mkeiit.ru/bells.png";
    private static final LocalDate MONDAY=LocalDate.of(2026,10,19);
    private final Map<String,byte[]> pages=new HashMap<>();
    private final Queue<String> requests=new ConcurrentLinkedQueue<>();
    private Field cache;
    private Object saved;
    private Context context;
    private File directory;

    private byte[] fixture(String name)throws IOException{
        try(InputStream input=getClass().getResourceAsStream("/"+name)){
            assertNotNull(name,input);
            return input.readAllBytes();
        }
    }
    private void transport(boolean warm)throws Exception{
        cache.set(null,new ConditionalHttpCache(directory,(url,headers,limit)->{
            requests.add(url);
            if(!pages.containsKey(url))throw new IOException("unexpected URL "+url);
            if(warm){
                if(!"\"v1\"".equals(headers.get("If-None-Match")))throw new IOException("missing validator "+url);
                return new ConditionalHttpCache.Response(304,null);
            }
            ConditionalHttpCache.Response response=new ConditionalHttpCache.Response(200,pages.get(url));
            response.etag="\"v1\"";
            if(url.endsWith(".htm"))response.charset="windows-1251";
            return response;
        }));
    }
    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();
        ScheduleStore.close();
        context.deleteDatabase("offline.db");
        cache=CachedNetwork.class.getDeclaredField("cache");cache.setAccessible(true);saved=cache.get(null);
        directory=new File(context.getCacheDir(),"http-test");
        StringBuilder index=new StringBuilder("<div class=sp-wrap><div class=sp-head>Расписание звонков</div>"
            +"<div class=sp-body><a href='"+BELLS+"'>Звонки</a></div></div>");
        for(int i=0;i<WEEKS.length;i++){
            String root="https://mkeiit.ru/wp-content/uploads/2025/raspisanie/"+WEEKS[i]+"/";
            index.append("<a href='").append(root).append("cg.htm'>Неделя</a>");
            pages.put(root+"cg.htm",fixture("groups.html"));
            pages.put(root+"cg557.htm",fixture(i==0?"group-windows1251.html":"next-week.html"));
            for(String file:new String[]{"cp.htm",TEACHER})
                pages.put(root+file,fixture("teachers/"+WEEKS[i]+"-"+file));
        }
        pages.put(Timetable.SOURCE,index.toString().getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        Bitmap image=Bitmap.createBitmap(48,64,Bitmap.Config.ARGB_8888);
        assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,bytes));image.recycle();
        pages.put(BELLS,bytes.toByteArray());
    }
    @After public void close()throws Exception{
        ScheduleStore.close();
        if(cache!=null)cache.set(null,saved);
    }
    private static Field activityField(String name)throws Exception{
        Field f=MainActivity.class.getDeclaredField(name);f.setAccessible(true);return f;
    }
    public static class ConnectivityActivity extends MainActivity {
        final java.util.concurrent.CountDownLatch queried=new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        volatile boolean armed;
        @Override public Object getSystemService(String service){
            if(armed && CONNECTIVITY_SERVICE.equals(service)){
                queried.countDown();
                try{release.await(10,java.util.concurrent.TimeUnit.SECONDS);}
                catch(InterruptedException stopped){Thread.currentThread().interrupt();}
            }
            return super.getSystemService(service);
        }
    }

    private void openSavedTeacher(boolean fresh)throws Exception{
        transport(false);
        assertEquals(0,Repository.refresh(context,MONDAY,null,null).retryAt);
        Teachers.Schedule saved=TeacherRepository.refreshOne(context,TEACHER,true).schedules.get(TEACHER);
        if(!fresh){
            Teachers.Schedule stale=new Teachers.Schedule();
            stale.checked=System.currentTimeMillis()-Repository.DAY-1;stale.weeks=saved.weeks;
            ScheduleStore.get(context).saveTeacher(TEACHER,stale,null);
        }
        ScheduleStore.close();
        requests.clear();
        org.robolectric.android.controller.ActivityController<ConnectivityActivity> controller=
            Robolectric.buildActivity(ConnectivityActivity.class).create().start().visible();
        ConnectivityActivity screen=controller.get();
        try{
            Shadows.shadowOf(screen.getSystemService(android.net.ConnectivityManager.class)).clearAllNetworks();
            activityField("selectedTab").set(screen,1);
            activityField("selectedTeacherId").set(screen,TEACHER);
            activityField("teacherDay").set(screen,MONDAY);
            screen.armed=true;
            if(fresh)screen.release.countDown();
            java.lang.reflect.Method load=MainActivity.class.getDeclaredMethod("loadTeacher",String.class);
            load.setAccessible(true);load.invoke(screen,TEACHER);
            Field current=LatestTeacherLoad.class.getDeclaredField("current");current.setAccessible(true);
            java.util.concurrent.Future<?> work=(java.util.concurrent.Future<?>)current.get(activityField("teacherLoads").get(screen));
            if(fresh){
                work.get(5,java.util.concurrent.TimeUnit.SECONDS);
                assertEquals("unnecessary connectivity check",1,screen.queried.getCount());
            }else assertTrue(screen.queried.await(5,java.util.concurrent.TimeUnit.SECONDS));
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            android.view.View root=(android.view.View)activityField("root").get(screen);
            assertNotNull("saved teacher waiting on system service",GroupUiTest.find(root,"Березин Д.В."));
            screen.release.countDown();
            work.get(5,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertFalse(activityField("teacherLoading").getBoolean(screen));
            assertTrue(requests.isEmpty());
        }finally{
            screen.armed=false;screen.release.countDown();controller.stop().destroy();
        }
    }

    @Test public void freshTeacherSkipsNetworkService()throws Exception{openSavedTeacher(true);}
    @Test public void savedTeacherVisibleBeforeConnectivityReturns()throws Exception{openSavedTeacher(false);}

    @Test public void visibleTeacherIsCheckedBeforeBackgroundHistory()throws Exception{
        transport(false);
        assertEquals(0,Repository.refresh(context,MONDAY,null,null).retryAt);
        ScheduleStore store=ScheduleStore.get(context);
        Teachers.State catalogue=store.teacher(null);
        Set<String> slow=new HashSet<>();
        for(Teachers.Entry entry:catalogue.entries.values()){
            if(entry.id.equals(TEACHER) || entry.urls.size()!=2)continue;
            store.saveTeacher(entry.id,null,null);
            for(Map.Entry<LocalDate,String> week:entry.urls.entrySet()){
                slow.add(week.getValue());
                String html="<h1>Преподаватель: "+entry.name+"</h1><table class=inf><tr><td>"+
                    week.getKey().format(Timetable.DATE)+"</td><td>1</td><td>Занятие</td></tr></table>";
                pages.put(week.getValue(),html.getBytes("windows-1251"));
            }
            if(slow.size()==6)break;
        }
        assertEquals(6,slow.size());
        store.saveTeacher(TEACHER,null,null);
        requests.clear();
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch blocked=new java.util.concurrent.CountDownLatch(3);
        cache.set(null,new ConditionalHttpCache(directory,(url,headers,limit)->{
            requests.add(url);
            if(slow.contains(url)){
                blocked.countDown();
                try{if(!release.await(20,java.util.concurrent.TimeUnit.SECONDS))throw new IOException("timeout");}
                catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new InterruptedIOException();}
            }
            if(!pages.containsKey(url))throw new IOException(url);
            ConditionalHttpCache.Response r=new ConditionalHttpCache.Response(200,pages.get(url));
            if(url.endsWith(".htm"))r.charset="windows-1251";
            return r;
        }));
        org.robolectric.android.controller.ActivityController<MainActivity> controller=
            Robolectric.buildActivity(MainActivity.class).create().start().visible();
        try{
            MainActivity screen=controller.get();
            activityField("selectedDay").set(screen,MONDAY);
            activityField("selectedTab").setInt(screen,1);
            activityField("selectedTeacherId").set(screen,TEACHER);
            activityField("teacherDay").set(screen,MONDAY.plusWeeks(1));
            java.lang.reflect.Method update=MainActivity.class.getDeclaredMethod("update");update.setAccessible(true);
            update.invoke(screen);
            assertTrue(blocked.await(10,java.util.concurrent.TimeUnit.SECONDS));
            String selected=catalogue.entries.get(TEACHER).urls.get(MONDAY.plusWeeks(1));
            assertTrue("visible teacher queued behind three unrelated people",requests.contains(selected));
            long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while(!store.teacher(null).schedules.containsKey(TEACHER) && System.nanoTime()<until)Thread.sleep(5);
            assertTrue(store.teacher(null).schedules.containsKey(TEACHER));
            release.countDown();
            Workers.refresh.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(4,store.teacher(null).schedules.size());
            assertEquals(1,Collections.frequency(requests,selected));
            assertTrue(store.teacher(null).errors.isEmpty());
        }finally{
            release.countDown();controller.stop().destroy();
            Workers.refresh.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    @Test public void transientDialogsCloseWithScreen()throws Exception{
        org.robolectric.android.controller.ActivityController<MainActivity> controller=
            Robolectric.buildActivity(MainActivity.class).create().start().visible();
        MainActivity screen=controller.get();
        ((android.view.View)activityField("monthLabel").get(screen)).performClick();
        android.app.Dialog calendar=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        File file=new File(context.getCacheDir(),"preview.png");
        java.nio.file.Files.write(file.toPath(),pages.get(BELLS));
        java.lang.reflect.Method full=MainActivity.class.getDeclaredMethod("fullscreenBells",BellBitmap.class);
        full.setAccessible(true);full.invoke(screen,BellBitmap.load(file,320*640));
        android.app.Dialog image=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        screen.showUpdateDialog("Выпуск","Проверка");
        android.app.Dialog alert=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(calendar.isShowing() && image.isShowing() && alert.isShowing());
        controller.stop().destroy();
        try{
            assertFalse("calendar left behind",calendar.isShowing());
            assertFalse("full image left behind",image.isShowing());
            assertFalse("update alert left behind",alert.isShowing());
        }finally{alert.dismiss();image.dismiss();calendar.dismiss();}
    }

    @Test public void manualRefreshSurvivesRotationWithoutSecondRequest()throws Exception{
        java.util.concurrent.CountDownLatch started=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch interrupted=new java.util.concurrent.CountDownLatch(1);
        cache.set(null,new ConditionalHttpCache(directory,(url,headers,limit)->{
            requests.add(url);
            if(url.equals(Timetable.SOURCE)){
                started.countDown();
                try{if(!release.await(20,java.util.concurrent.TimeUnit.SECONDS))throw new IOException("timeout");}
                catch(InterruptedException stopped){
                    interrupted.countDown();Thread.currentThread().interrupt();throw new InterruptedIOException();
                }
            }
            if(!pages.containsKey(url))throw new IOException("unexpected URL "+url);
            ConditionalHttpCache.Response r=new ConditionalHttpCache.Response(200,pages.get(url));
            if(url.endsWith(".htm"))r.charset="windows-1251";
            return r;
        }));
        context.getSharedPreferences("updates",0).edit().putLong("last_check",System.currentTimeMillis()).apply();
        org.robolectric.android.controller.ActivityController<MainActivity> controller=
            Robolectric.buildActivity(MainActivity.class).create().start().visible();
        try{
            MainActivity first=controller.get();
            Shadows.shadowOf(first.getSystemService(android.net.ConnectivityManager.class)).clearAllNetworks();
            controller.resume();
            activityField("selectedDay").set(first,MONDAY);
            java.lang.reflect.Method update=MainActivity.class.getDeclaredMethod("update");update.setAccessible(true);
            update.invoke(first);
            assertTrue(started.await(5,java.util.concurrent.TimeUnit.SECONDS));
            controller.recreate();
            MainActivity second=controller.get();
            assertNotSame(first,second);assertTrue(first.isDestroyed());
            assertTrue("rotation lost the refresh",activityField("busy").getBoolean(second));
            assertFalse(((android.view.View)activityField("refresh").get(second)).isEnabled());
            release.countDown();
            long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while(activityField("busy").getBoolean(second) && System.nanoTime()<until){
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                Thread.sleep(5);
            }
            assertFalse(activityField("busy").getBoolean(second));
            assertTrue(((android.view.View)activityField("refresh").get(second)).isEnabled());
            assertEquals(1,interrupted.getCount());
            assertEquals(1,Collections.frequency(requests,Timetable.SOURCE));
            Repository.Snapshot data=(Repository.Snapshot)activityField("data").get(second);
            assertEquals(2,data.weeks.size());assertEquals(0,data.retryAt);
            Workers.refresh.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(2,Repository.read(context).weeks.size());
            assertNotNull(data.bells);assertTrue(data.checked>0);
        }finally{
            release.countDown();controller.pause().stop().destroy();
            Workers.refresh.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
        }
    }
    @Test public void groupSwitchAndExitStillCancelTheLastSubscriber()throws Exception{
        for(boolean switchGroup:new boolean[]{true,false}){
            GroupSettings.select(context,Timetable.DEFAULT_GROUP);
            java.util.concurrent.CountDownLatch started=new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.CountDownLatch cancelled=new java.util.concurrent.CountDownLatch(1);
            cache.set(null,new ConditionalHttpCache(directory,(url,headers,limit)->{
                started.countDown();
                try{new java.util.concurrent.CountDownLatch(1).await(10,java.util.concurrent.TimeUnit.SECONDS);}
                catch(InterruptedException stopped){cancelled.countDown();Thread.currentThread().interrupt();}
                throw new InterruptedIOException();
            }));
            org.robolectric.android.controller.ActivityController<MainActivity> controller=
                Robolectric.buildActivity(MainActivity.class).create().start().visible();
            MainActivity screen=controller.get();
            try{
                java.lang.reflect.Method update=MainActivity.class.getDeclaredMethod("update");update.setAccessible(true);
                update.invoke(screen);
                assertTrue(started.await(5,java.util.concurrent.TimeUnit.SECONDS));
                if(switchGroup){
                    java.lang.reflect.Method select=MainActivity.class.getDeclaredMethod("selectGroup",String.class);
                    select.setAccessible(true);select.invoke(screen,"2Б1");
                    assertFalse(activityField("busy").getBoolean(screen));
                    assertNull(activityField("runningRefresh").get(screen));
                }else controller.stop().destroy();
                assertTrue("orphaned network request",cancelled.await(5,java.util.concurrent.TimeUnit.SECONDS));
                Workers.refresh.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
            }finally{
                if(!screen.isDestroyed())controller.stop().destroy();
                GroupSettings.select(context,Timetable.DEFAULT_GROUP);
            }
        }
    }
    private void verifyOffline()throws Exception{
        Repository.Snapshot group=Repository.read(context);
        assertEquals(2,group.weeks.size());
        Timetable.Week first=group.weeks.stream().filter(w->MONDAY.equals(w.start)).findFirst().get();
        assertEquals("Березин Д.В.",first.days.get(MONDAY).get(0).teacher);
        assertNotNull(group.bells);
        BellBitmap image=BellBitmap.load(ScheduleStore.get(context).image(group.bells.fingerprint),320*640);
        assertNotNull(image);
        assertEquals(48,image.width);assertEquals(64,image.height);
        Teachers.State teachers=TeacherRepository.read(context,TEACHER);
        assertEquals(65,teachers.entries.size());
        assertEquals("Березин Д.В.",teachers.entries.get(TEACHER).name);
        assertEquals(2,teachers.schedules.get(TEACHER).weeks.size());
        assertEquals(Collections.singleton(TEACHER),teachers.visited);
        assertEquals(2,teachers.catalogueUrls.size());
    }
    @Test public void systemCacheEvictionPreservesOfflineSchedulesAndBells()throws Exception{
        directory=new File(context.getFilesDir(),"http-resources");
        transport(false);
        assertEquals(0,Repository.refresh(context,MONDAY,null,null).retryAt);
        TeacherRepository.refreshOne(context,TEACHER,true);
        assertTrue(directory.isDirectory());
        cache.set(null,null);
        CachedNetwork.cache(context);
        assertFalse(directory.exists());
        directory=new File(context.getCacheDir(),"http-resources");
        assertTrue(directory.isDirectory());
        transport(true);
        assertEquals(0,Repository.refresh(context,MONDAY,null,null).retryAt);
        for(File f:Objects.requireNonNull(directory.listFiles()))assertTrue(f.delete());
        assertTrue(directory.delete());
        ScheduleStore.close();
        verifyOffline();
        transport(false);
        assertEquals(0,Repository.refresh(context,MONDAY,null,null).retryAt);
        assertTrue(directory.isDirectory());
        verifyOffline();
    }
    @Test public void existingAndroidCacheWinsOverLegacyFiles()throws Exception{
        File old=new File(context.getFilesDir(),"http-resources");
        File current=new File(context.getCacheDir(),"http-resources");
        assertTrue(old.mkdirs());
        assertTrue(current.mkdirs());
        assertTrue(new File(old,"old.http").createNewFile());
        File keep=new File(current,"new.http");
        assertTrue(keep.createNewFile());
        cache.set(null,null);
        CachedNetwork.cache(context);
        assertFalse(old.exists());
        assertTrue(keep.isFile());
    }
    @Test public void rejectedPagesCannotPoisonLaterConditionalRequests()throws Exception{
        transport(false);
        assertEquals(0,Repository.refresh(context,MONDAY,null,null).retryAt);
        TeacherRepository.refreshOne(context,TEACHER,true);
        String root="https://mkeiit.ru/wp-content/uploads/2025/raspisanie/"+WEEKS[0]+"/";
        for(String target:new String[]{root+"cg557.htm",root+TEACHER,root+"cp.htm",root+"cg.htm",BELLS,Timetable.SOURCE}){
            java.util.concurrent.atomic.AtomicInteger hits=new java.util.concurrent.atomic.AtomicInteger();
            cache.set(null,new ConditionalHttpCache(directory,(url,headers,limit)->{
                if(!target.equals(url))return new ConditionalHttpCache.Response(304,null);
                boolean first=hits.incrementAndGet()==1;
                if(!first && "\"same\"".equals(headers.get("If-None-Match")))
                    return new ConditionalHttpCache.Response(304,null);
                byte[] body=first?"<table>interrupted".getBytes(StandardCharsets.US_ASCII):pages.get(url);
                ConditionalHttpCache.Response response=new ConditionalHttpCache.Response(200,body);
                response.etag="\"same\"";
                if(url.endsWith(".htm"))response.charset="windows-1251";
                return response;
            }));
            try{
                assertTrue(target,Repository.refresh(context,MONDAY,null,null).retryAt>0);
                assertNotEquals(Timetable.SOURCE,target);
            }catch(IOException expected){assertEquals(Timetable.SOURCE,target);}
            verifyOffline();
            Repository.Snapshot recovered=Repository.refresh(context,MONDAY,null,null);
            assertEquals("invalid response stuck in cache for "+target,0,recovered.retryAt);
            assertEquals(target,2,hits.get());
            verifyOffline();
        }
    }
    private static byte[] picture(Bitmap.CompressFormat format){
        int[] pixels=new int[128*96];
        Random random=new Random(31);
        for(int i=0;i<pixels.length;i++)pixels[i]=random.nextInt()|0xff000000;
        Bitmap image=Bitmap.createBitmap(pixels,128,96,Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try{assertTrue(image.compress(format,92,out));}
        finally{image.recycle();}
        return out.toByteArray();
    }
    @Test public void incompletePicturesCannotReplaceOfflineBells()throws Exception{
        transport(false);
        Repository.Snapshot initial=Repository.refresh(context,MONDAY,null,null);
        assertEquals(0,initial.retryAt);
        byte[] previous=pages.get(BELLS);
        for(Bitmap.CompressFormat format:new Bitmap.CompressFormat[]{
                Bitmap.CompressFormat.PNG,Bitmap.CompressFormat.JPEG,Bitmap.CompressFormat.WEBP_LOSSY}){
            byte[] full=picture(format);
            pages.put(BELLS,Arrays.copyOf(full,full.length*3/4));
            Repository.Snapshot partial=Repository.refresh(context,MONDAY,null,null);
            assertTrue("accepted a truncated "+format,partial.retryBells && partial.retryAt>0);
            assertEquals(initial.bells.fingerprint,partial.bells.fingerprint);
            ScheduleStore.close();
            Bells.Image saved=Repository.read(context).bells;
            assertNotNull(saved);
            File file=ScheduleStore.get(context).image(saved.fingerprint);
            assertArrayEquals(previous,java.nio.file.Files.readAllBytes(file.toPath()));
            pages.put(BELLS,full);
            initial=Repository.refresh(context,MONDAY,null,null);
            assertEquals("failed to restore valid "+format,0,initial.retryAt);
            assertEquals(ConditionalHttpCache.hash(full),initial.bells.fingerprint);
            previous=full;
        }
    }
    @Test public void cancelledTeacherPreviewResumesAfterColdStart()throws Exception{
        transport(false);
        assertEquals(0,Repository.refresh(context,MONDAY,null,null).retryAt);
        Teachers.Entry teacher=TeacherRepository.refreshOne(context,TEACHER,true).entries.get(TEACHER);
        String first=teacher.urls.get(MONDAY),second=teacher.urls.get(MONDAY.plusWeeks(1));
        byte[] page=pages.get(first);
        byte[] changed=Arrays.copyOf(page,page.length+1);changed[page.length]='\n';
        pages.put(first,changed);
        try{
            assertThrows(InterruptedIOException.class,()->TeacherRepository.refreshOne(context,TEACHER,true,MONDAY,
                false,partial->Thread.currentThread().interrupt()));
        }finally{Thread.interrupted();}
        ScheduleStore.close();
        Teachers.Schedule preview=TeacherRepository.read(context,TEACHER).schedules.get(TEACHER);
        assertEquals(0,preview.checked);assertEquals(2,preview.weeks.size());
        assertEquals(Collections.singleton(second),preview.retryUrls);
        requests.clear();transport(true);
        Teachers.Schedule done=TeacherRepository.refreshOne(context,TEACHER,false).schedules.get(TEACHER);
        assertEquals(Collections.singletonList(second),new ArrayList<>(requests));
        assertTrue(done.retryUrls.isEmpty());assertTrue(done.checked>0);
        ScheduleStore.close();
        verifyOffline();
    }
    @Test public void failedTeacherBatchRetriesAfterColdStart()throws Exception{
        transport(false);
        assertEquals(0,Repository.refresh(context,MONDAY,null,null).retryAt);
        TeacherRepository.refreshOne(context,TEACHER,true);
        java.nio.charset.Charset charset=java.nio.charset.Charset.forName("windows-1251");
        for(String url:pages.keySet())if(url.endsWith(TEACHER)){
            String html=new String(pages.get(url),charset);
            pages.put(url,html.replace("МДК.02.01","Практика").getBytes(charset));
        }
        android.database.sqlite.SQLiteDatabase db=ScheduleStore.get(context).rows.getWritableDatabase();
        db.execSQL("CREATE TRIGGER reject_visits BEFORE INSERT ON records WHEN NEW.owner='visits' "
            +"BEGIN SELECT RAISE(ABORT, 'test write failure'); END");
        Repository.Snapshot failed=Repository.refresh(context,MONDAY,null,null);
        assertTrue(failed.retryTeachers);
        assertFalse(failed.syncMessage.contains("преподавателей: 1"));
        db.execSQL("DROP TRIGGER reject_visits");
        ScheduleStore.close();
        assertEquals(Collections.singleton(TEACHER),Repository.read(context).retryTeacherIds);
        assertFalse(hasSubject("Практика"));
        requests.clear();
        transport(true);
        Repository.Snapshot restored=Repository.automatic(context,Timetable.DEFAULT_GROUP,MONDAY,null,null);
        assertEquals(restored.syncMessage,0,restored.retryAt);
        assertEquals(2,requests.size());
        assertTrue(requests.stream().allMatch(url->url.endsWith(TEACHER)));
        ScheduleStore.close();
        assertNull(Repository.read(context).retryTeacherIds);
        assertTrue(hasSubject("Практика"));
        verifyOffline();
    }
    private boolean hasSubject(String subject){
        return TeacherRepository.read(context,TEACHER).schedules.get(TEACHER).weeks.stream()
            .flatMap(w->w.days.values().stream()).flatMap(List::stream).anyMatch(l->l.subject.equals(subject));
    }
    @Test public void unchangedBackgroundCheckKeepsTeacherLazyAfterRestart()throws Exception{
        transport(false);
        Repository.refresh(context,MONDAY,null,null);
        Teachers.Schedule previous=TeacherRepository.refreshOne(context,TEACHER,true).schedules.get(TEACHER);
        ScheduleStore.close();
        requests.clear();transport(true);
        TeacherRepository.RefreshResult result=TeacherRepository.refreshVisited(context);
        assertEquals(0,result.failed);assertEquals(0,result.changed);assertEquals(2,requests.size());
        assertTrue("unopened schedules retained after 304",TeacherRepository.read(context).schedules.isEmpty());
        Teachers.Schedule opened=TeacherRepository.read(context,TEACHER).schedules.get(TEACHER);
        assertTrue(opened.checked>=previous.checked);assertEquals(2,opened.weeks.size());
        assertEquals(2,requests.size());verifyOffline();
    }
    @Test public void changedSecondColdWeekKeepsTheUnchangedFirstWithoutRepeatingRequests()throws Exception{
        transport(false);Repository.refresh(context,MONDAY,null,null);
        Teachers.Entry teacher=TeacherRepository.refreshOne(context,TEACHER,true).entries.get(TEACHER);
        String second=teacher.urls.get(MONDAY.plusWeeks(1));
        ScheduleStore.close();requests.clear();
        java.nio.charset.Charset charset=java.nio.charset.Charset.forName("windows-1251");
        String html=new String(pages.get(second),charset);
        assertTrue(html.contains("МДК.02.01"));
        pages.put(second,html.replace("МДК.02.01","Практика").getBytes(charset));
        TeacherRepository.RefreshResult result=TeacherRepository.refreshVisited(context);
        assertEquals(0,result.failed);assertEquals(1,result.changed);assertEquals(2,requests.size());
        ScheduleStore.close();verifyOffline();assertTrue(hasSubject("Практика"));
    }
    @Test public void coldCheckAllowsOpeningDuringNetworkAndKeepsWeeksOnFailure()throws Exception{
        transport(false);Repository.refresh(context,MONDAY,null,null);
        Teachers.Entry teacher=TeacherRepository.refreshOne(context,TEACHER,true).entries.get(TEACHER);
        String second=teacher.urls.get(MONDAY.plusWeeks(1));
        ScheduleStore.close();requests.clear();
        java.util.concurrent.atomic.AtomicReference<Teachers.Schedule> visible=new java.util.concurrent.atomic.AtomicReference<>();
        cache.set(null,new ConditionalHttpCache(directory,(url,headers,limit)->{
            requests.add(url);
            if(url.equals(second))visible.set(TeacherRepository.read(context,TEACHER).schedules.get(TEACHER));
            return new ConditionalHttpCache.Response(304,null);
        }));
        assertEquals(0,TeacherRepository.refreshVisited(context).failed);
        Teachers.Schedule after=TeacherRepository.read(context).schedules.get(TEACHER);
        assertSame(visible.get().weeks,after.weeks);assertTrue(after.checked>=visible.get().checked);
        assertEquals(2,requests.size());
        ScheduleStore.close();requests.clear();
        cache.set(null,new ConditionalHttpCache(directory,(url,headers,limit)->{
            requests.add(url);
            if(url.equals(second))throw new IOException("second page offline");
            return new ConditionalHttpCache.Response(304,null);
        }));
        assertEquals(1,TeacherRepository.refreshVisited(context).failed);assertEquals(2,requests.size());
        ScheduleStore.close();verifyOffline();
        Teachers.Schedule failed=TeacherRepository.read(context,TEACHER).schedules.get(TEACHER);
        assertEquals(Collections.singleton(second),failed.retryUrls);
        requests.clear();transport(true);
        assertEquals(0,TeacherRepository.refreshVisited(context,null,true).failed);
        assertEquals(Collections.singletonList(second),new ArrayList<>(requests));
    }
    @Test public void oldWeekFormatAndDamagedWeekNeverBypassFullRead()throws Exception{
        transport(false);Repository.refresh(context,MONDAY,null,null);
        Teachers.Entry teacher=TeacherRepository.refreshOne(context,TEACHER,true).entries.get(TEACHER);
        String first=teacher.urls.get(MONDAY),owner="teacher/"+TEACHER;
        Rows rows=ScheduleStore.get(context).rows;
        byte[] current=rows.read(owner).get(first);
        // Existing readers can still decode the original object.
        Teachers.Week week=ScheduleStore.decode(current,Teachers.Week.class);
        assertEquals(MONDAY,week.start);
        ByteArrayOutputStream old=new ByteArrayOutputStream();
        try(ObjectOutputStream out=new ObjectOutputStream(old)){out.writeObject(week);}
        rows.write(Collections.singletonMap(owner,Collections.singletonMap(first,old.toByteArray())));
        ScheduleStore.close();requests.clear();transport(true);
        assertEquals(0,TeacherRepository.refreshVisited(context).failed);
        assertEquals(2,TeacherRepository.read(context).schedules.get(TEACHER).weeks.size());
        assertEquals(2,requests.size());
        current[current.length-1]^=1;
        ScheduleStore.get(context).rows.write(Collections.singletonMap(owner,Collections.singletonMap(first,current)));
        ScheduleStore.close();requests.clear();
        assertEquals(0,TeacherRepository.refreshVisited(context).failed);
        assertEquals(2,requests.size());
        Teachers.Schedule restored=TeacherRepository.read(context).schedules.get(TEACHER);
        assertEquals(2,restored.weeks.size());assertEquals(week.fingerprint,Teachers.publishedWeek(restored,MONDAY,teacher.name).fingerprint);
        ScheduleStore.close();verifyOffline();
    }
    @Test public void twoPublishedWeeksSurviveRestartAnd304()throws Exception{
        transport(false);
        Repository.Snapshot initial=Repository.refresh(context,MONDAY,null,null);
        assertEquals(initial.syncMessage,0,initial.retryAt);
        assertEquals(39,initial.groups.size());
        TeacherRepository.refreshOne(context,TEACHER,true);
        assertEquals(pages.keySet(),new HashSet<>(requests));
        assertEquals(pages.size(),requests.size());
        ScheduleStore.close();
        requests.clear();
        verifyOffline();
        assertTrue(requests.isEmpty());
        transport(true);
        Repository.Snapshot next=Repository.refresh(context,MONDAY,
                s->fail("unchanged group callback"),s->fail("unchanged teacher callback"));
        assertEquals("Изменений нет",next.syncMessage);
        assertEquals(0,next.retryAt);
        assertEquals(pages.keySet(),new HashSet<>(requests));
        assertEquals(pages.size(),requests.size());
        ScheduleStore.close();
        requests.clear();
        verifyOffline();
        assertTrue(requests.isEmpty());
    }
}
