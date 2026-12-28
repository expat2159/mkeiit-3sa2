package ru.mkeiit.schedule;

import android.content.Context;
import java.io.*;
import java.nio.file.Files;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static ru.mkeiit.schedule.RepositoryConcurrencyTest.*;

/** Deterministic site changes, damaged files and partial failures. No live network. */
public class SyncRecoveryTest {
    static final String GROUP=Timetable.DEFAULT_GROUP, ID="cp1.htm", NAME="Иванов И.И.";
    static final LocalDate NOW=LocalDate.now(ZoneId.of("Europe/Moscow")).with(DayOfWeek.MONDAY);
    static final String BELLS="https://mkeiit.ru/b.png";
    static final String INDEX="<div class=sp-wrap><div class=sp-head>Расписание звонков</div>"
        +"<div class=sp-body><a href='"+BELLS+"'>Картинка</a></div></div>";
    final Map<String,String> pages=new ConcurrentHashMap<>();
    final Queue<String> calls=new ConcurrentLinkedQueue<>();
    final Context ctx;
    final String current=base(NOW);

    SyncRecoveryTest() throws Exception {
        File dir=Files.createTempDirectory("sync-recovery").toFile();
        ctx=new Context(dir);
        pages.put(Timetable.SOURCE,INDEX);
        pages.put(BELLS,"image");
        addWeek(NOW);
        CachedNetwork.reset(new File(dir,"http"),this::serve);
        check(Repository.refresh(ctx).retryAt==0,"seed failed");
        calls.clear();
    }
    void addWeek(LocalDate start){
        String url=base(start);
        pages.put(Timetable.SOURCE,pages.get(Timetable.SOURCE)+"<a href='"+url+"cg.htm'>Неделя</a>");
        pages.put(url+"cg.htm","<a href='cg1.htm'>3СА2</a><a href='cp.htm'>Преподаватели</a>");
        pages.put(url+"cg1.htm",group(start,"Алгебра"));
        pages.put(url+"cp.htm",catalog(NAME));
        pages.put(url+ID,teacher(start,NAME));
    }
    static String catalog(String name){
        return "<h1>Список преподавателей</h1><table class=inf><tr><td><a href='"+ID+"'>"+name+"</a></td></tr></table>";
    }
    ConditionalHttpCache.Response serve(String url)throws IOException{
        calls.add(url);
        String page=pages.get(url);
        if(page==null)throw new IOException("missing page "+url);
        return OptimizationTest.ok(page);
    }
    void pages() throws Exception {
        String good=pages.get(current+"cg1.htm");
        String nested=good.replace("Алгебра","<table><tr><td>Пара</td></tr></table>");
        for(String file:new String[]{"index.html","groups.html","group-windows1251.html","next-week.html","teachers/19.10.26-24.10.26-cp19.htm"})
            Timetable.requireTableEnd(Files.readAllBytes(new File("tests/fixtures",file).toPath()));
        Timetable.requireTableEnd(("<!-- <table> -->"+nested.replace("</table>","</TABLE >")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Repository.Snapshot initial=Repository.read(ctx);
        for(String invalid:new String[]{
            group(NOW.plusWeeks(3),"Чужая неделя"),
            good.replace(NOW.format(LONG),"31.02.2026"),
            good.substring(0,good.indexOf("<td>1")),
            good.substring(0,good.indexOf("</table>")),
            "<table></table>"+good.substring(0,good.indexOf("</table>")),
            nested.substring(0,nested.lastIndexOf("</table>")),
            good.replace("colspan=2","colspan=1"),
            good.replaceFirst("<td>","<td rowspan=2>")
        }){
            pages.put(current+"cg1.htm",invalid);
            Repository.Snapshot rejected=Repository.refresh(ctx);
            check(rejected.retryWeeks.contains(NOW) && rejected.checked==initial.checked,"bad page accepted "+invalid);
            check(Repository.read(ctx).weeks.get(0)==initial.weeks.get(0),"lost valid week");
        }
        pages.put(current+"cg.htm",pages.get(current+"cg.htm").replace("cg1.htm","cg7.htm"));
        pages.put(current+"cg7.htm",good);
        Repository.Snapshot moved=Repository.refresh(ctx);
        check(moved.retryAt==0 && "Изменений нет".equals(moved.syncMessage),"URL change counted as content change");
        check(moved.weeks.size()==1 && moved.weeks.get(0).url.endsWith("cg7.htm"),"new URL not saved");
        pages.put(current+"cg7.htm",good.replace("Алгебра",""));
        Repository.Snapshot empty=Repository.refresh(ctx);
        check(empty.retryAt==0 && empty.weeks.get(0).days.get(NOW).isEmpty(),"genuine empty day rejected");
        System.out.println("PASS: incomplete HTML, invalid dates and wrong weeks keep old lessons; new URL and valid empty day accepted");
    }
    void shortWeek() throws Exception {
        LocalDate wed=NOW.plusDays(2);
        addWeek(NOW.plusWeeks(1));
        pages.put(current+ID,teacher(wed,NAME));
        Repository.refresh(ctx);
        TeacherRepository.refreshOne(ctx,ID,true);
        calls.clear();
        TeacherRepository.refreshOne(ctx,ID,false);
        check(calls.isEmpty(),"fresh teacher week without Monday downloaded again");
        for(String invalid:new String[]{null,teacher(NOW.plusWeeks(2),NAME),teacher(wed,"Супер"+NAME),
                teacher(wed,NAME).replaceFirst("<td>","<td rowspan=2>")}){
            if(invalid==null)pages.remove(current+ID);else pages.put(current+ID,invalid);
            try{TeacherRepository.refreshOne(ctx,ID,true);throw new AssertionError("incorrect teacher page accepted");}
            catch(IOException expected){}
            Teachers.Schedule schedule=TeacherRepository.read(ctx,ID).schedules.get(ID);
            check(schedule.weeks.size()==2 && Teachers.week(schedule,wed)!=null,"lost previously saved Wednesday");
        }
        System.out.println("PASS: short teacher week, teacher identity, retry and offline preservation");
    }
    void ownerAndRetry()throws Exception{
        Teachers.State original=TeacherRepository.refreshOne(ctx,ID,true);
        Teachers.Schedule saved=original.schedules.get(ID);
        calls.clear();
        pages.remove(current+ID);
        try{TeacherRepository.refreshOne(ctx,ID,true);throw new AssertionError("network failure ignored");}
        catch(IOException expected){}
        for(int i=0;i<3;i++)TeacherRepository.refreshOne(ctx,ID,false);
        check(calls.size()==1,"repeated automatic checks after error: "+calls);
        check(original.errors.isEmpty() && saved==original.schedules.get(ID),"already published snapshot was modified");
        pages.put(current+ID,teacher(NOW,NAME));
        check(TeacherRepository.refreshOne(ctx,ID,true).errors.isEmpty(),"manual refresh should bypass teacher delay");
        pages.put(current+"cp.htm",catalog("Петров П.П."));
        pages.remove(current+ID);
        Repository.refresh(ctx);
        Teachers.State changed=TeacherRepository.read(ctx,ID);
        check(changed.entries.get(ID).name.equals("Петров П.П."),"new catalogue absent");
        check(!changed.schedules.containsKey(ID) && !changed.visited.contains(ID),"old lessons leaked into reassigned teacher");
        check(original.schedules.get(ID)==saved && original.entries.get(ID).name.equals(NAME),"old snapshot changed");
        try{TeacherRepository.refreshOne(ctx,ID,true);throw new AssertionError("new page unavailable");}
        catch(IOException expected){}
        check(!TeacherRepository.read(ctx,ID).schedules.containsKey(ID),"old teacher shown after failure");
        addWeek(NOW.plusWeeks(1));
        check(Repository.refresh(ctx).retryCatalogue,"inconsistent names must not be merged");
        check(TeacherRepository.read(ctx,ID).entries.get(ID).name.equals("Петров П.П."),"lost last good catalogue");
        System.out.println("PASS: 1 failed request across 3 quick reopens; explicit retry, immutable snapshots, no owner mixing");
    }
    void firstVisitFailure()throws Exception{
        ScheduleStore store=ScheduleStore.get(ctx);
        pages.remove(current+ID);
        try{TeacherRepository.refreshOne(ctx,ID,false);throw new AssertionError("first request not attempted");}
        catch(IOException expected){}
        store.rows.teacherReads.set(0);
        for(int i=0;i<3;i++){
            check(TeacherRepository.read(ctx,ID).errors.containsKey(ID),"first error lost");
            check(!TeacherRepository.refreshOne(ctx,ID,false).schedules.containsKey(ID),"displayed an empty timetable");
        }
        check(calls.size()==1,"reopened first visit triggered network calls "+calls);
        check(store.rows.teacherReads.get()==0,"queried absent schedule "+store.rows.teacherReads.get()+" times");
        pages.put(current+ID,teacher(NOW,NAME));
        check(TeacherRepository.refreshOne(ctx,ID,true).schedules.containsKey(ID),"new data hidden after first failure");
        check(TeacherRepository.read(ctx,ID).errors.isEmpty(),"stale error after successful retry");
        System.out.println("PASS: no repeated network or database reads after an empty failed first visit");
    }
    void retryFailedTeacherWrite()throws Exception{
        pages.put(current+"cp.htm",catalog(NAME).replace("</tr>",
            "<td><a href='cp2.htm'>Петров П.П.</a></td></tr>"));
        pages.put(current+"cp2.htm",teacher(NOW,"Петров П.П."));
        Repository.refresh(ctx);
        TeacherRepository.refreshOne(ctx,"cp2.htm",true);
        Teachers.State saved=TeacherRepository.refreshOne(ctx,ID,true);
        Teachers.Schedule previous=saved.schedules.get(ID);
        pages.put(current+ID,teacher(NOW,NAME).replace("Математика","Химия"));
        ScheduleStore.get(ctx).rows.failNextTeacherWrite=true;
        Repository.Snapshot partial=Repository.refresh(ctx);
        check(partial.retryTeachers && partial.retryAt>0,"write failure reported as a successful refresh");
        check(!partial.syncMessage.contains("преподавателей: 1"),"reported an unsaved change");
        check(TeacherRepository.read(ctx,ID).schedules.get(ID)==previous,"uncommitted timetable escaped");
        check(partial.retryTeacherIds.contains(ID),"lost failed transaction IDs");
        Repository.Snapshot stored=ScheduleStore.decode(ScheduleStore.get(ctx).rows.read("status/"+GROUP).get("check"),
            Repository.Snapshot.class);
        check(stored.retryTeacherIds.equals(partial.retryTeacherIds),"failed teacher IDs not persisted");
        calls.clear();
        Repository.Snapshot retry=Repository.automatic(ctx,GROUP,NOW,null,null);
        check(retry.retryAt==0 && calls.contains(current+ID),"failed database write silently skipped on retry "+calls);
        check(retry.retryTeacherIds==null && calls.size()==partial.retryTeacherIds.size(),"unexpected requests "+calls);
        check(Teachers.lessons(TeacherRepository.read(ctx,ID).schedules.get(ID),NOW).get(0).subject.equals("Химия"),
            "retry did not publish the saved teacher");
        check(Teachers.lessons(previous,NOW).get(0).subject.equals("Математика"),"old snapshot changed");
        System.out.println("PASS: failed teacher transaction retains old data and retries the lost update");
    }
    void interruptedPartialUpdate()throws Exception{
        TeacherRepository.refreshOne(ctx,ID,true);
        pages.put(current+ID,teacher(NOW,NAME).replace("Математика","Химия"));
        ScheduleStore.get(ctx).rows.failNextTeacherWrite=true;
        Repository.Snapshot before=Repository.refresh(ctx);
        check(before.retryTeachers && before.retryTeacherIds.contains(ID),"no pending teacher");
        pages.put(current+"cg1.htm",group(NOW,"Биология"));
        CountDownLatch published=new CountDownLatch(1),hold=new CountDownLatch(1);
        FutureTask<Repository.Snapshot> task=new FutureTask<>(()->Repository.refresh(ctx,s->{
            published.countDown();
            try{hold.await();}catch(InterruptedException stopped){Thread.currentThread().interrupt();}
        }));
        Thread worker=new Thread(task);
        worker.start();
        try{
            check(published.await(5,TimeUnit.SECONDS),"changed week was not published");
            task.cancel(true);
            worker.join(2000);
            Workers.refresh.submit(()->{}).get(5,TimeUnit.SECONDS);
        }finally{hold.countDown();}
        Repository.Snapshot after=Repository.read(ctx);
        check(after.weeks.get(0).days.get(NOW).get(0).subject.equals("Биология"),"lost completed week");
        check(after.retryTeachers && before.retryTeacherIds.equals(after.retryTeacherIds)
            && before.retryAt==after.retryAt && before.weeksAttempted==after.weeksAttempted,
            "partial week publication discarded pending retry");
        for(int i=0;i<5;i++)Repository.read(ctx,"other"+i);
        Repository.Snapshot cold=Repository.read(ctx);
        check(cold.retryTeachers && before.retryTeacherIds.equals(cold.retryTeacherIds),"retry lost after eviction");
        calls.clear();
        check(Repository.automatic(ctx,GROUP,NOW,null,null).retryAt==0
            && calls.size()==1 && calls.contains(current+ID),"unexpected retry after cancellation "+calls);
        System.out.println("PASS: cancelled partial refresh preserves both completed weeks and unfinished retries");
    }
    void interruptedTeacherPreview()throws Exception{
        LocalDate later=NOW.plusWeeks(1);
        addWeek(later);
        Repository.refresh(ctx);
        TeacherRepository.refreshOne(ctx,ID,true);
        pages.put(current+ID,teacher(NOW,NAME).replace("Математика","Химия"));
        String second=base(later)+ID;
        pages.put(second,teacher(later,NAME).replace("Математика","Физика"));
        try{
            TeacherRepository.refreshOne(ctx,ID,true,NOW,false,partial->Thread.currentThread().interrupt());
            throw new AssertionError("teacher load ignored cancellation");
        }catch(InterruptedIOException stopped){check(Thread.interrupted(),"lost caller interrupt");}
        Teachers.Schedule preview=TeacherRepository.read(ctx,ID).schedules.get(ID);
        check(Teachers.lessons(preview,NOW).get(0).subject.equals("Химия"),"lost newly published week");
        check(Teachers.lessons(preview,later).get(0).subject.equals("Математика"),"lost second offline week");
        calls.clear();
        Teachers.Schedule done=TeacherRepository.refreshOne(ctx,ID,false).schedules.get(ID);
        check(calls.size()==1 && calls.contains(second),"expected only unfinished teacher page, got "+calls);
        check(Teachers.lessons(done,later).get(0).subject.equals("Физика"),"teacher preview passed as complete");
        check(preview.checked==0 && done.checked>0 && done.retryUrls.isEmpty(),"incorrect partial/full timestamps");
        System.out.println("PASS: cancelled teacher preview keeps previous weeks and resumes only unfinished requests");
    }
    void sharedCatalogue()throws Exception{
        Map<LocalDate,String> urls=new TreeMap<>();
        for(int i=0;i<5;i++)urls.put(NOW.plusWeeks(i),current+"cp.htm");
        CachedNetwork.catalogueParses.set(0);
        check(TeacherRepository.discover(ctx,urls),"four new publication dates ignored");
        check(calls.size()==1,"repeated download of shared catalogue");
        Teachers.Entry saved=TeacherRepository.read(ctx).entries.get(ID);
        check(saved.urls.keySet().equals(urls.keySet()),"shared catalogue lost dates");
        check(Collections.frequency(saved.urls.values(),current+ID)==urls.size(),"relative URLs resolved incorrectly");
        check(CachedNetwork.catalogueParses.get()==1,"shared catalogue parsed "+CachedNetwork.catalogueParses.get()+" times");
        CachedNetwork.server=OptimizationTest::unchanged;
        check(!TeacherRepository.discover(ctx,urls),"unchanged catalogue was replaced");
        check(CachedNetwork.catalogueParses.get()==1,"parsed a cached catalogue on 304");
        System.out.println("PASS: one download and one parse for five dates sharing one catalogue");
    }
    void catalogueMapping()throws Exception{
        LocalDate second=NOW.plusWeeks(1);
        addWeek(second);
        String a=current+"cp.htm",b=base(second)+"cp.htm";
        Map<LocalDate,String> urls=new TreeMap<>();
        urls.put(NOW,a);urls.put(second,b);
        TeacherRepository.discover(ctx,urls);
        CachedNetwork.server=OptimizationTest::unchanged;
        urls.put(NOW,b);urls.put(second,a);
        check(TeacherRepository.discover(ctx,urls),"swapped catalogue addresses were ignored on 304");
        Teachers.Entry saved=TeacherRepository.read(ctx).entries.get(ID);
        check(saved.urls.get(NOW).equals(base(second)+ID) && saved.urls.get(second).equals(current+ID),
            "wrong URLs reused across publication dates");
        CachedNetwork.catalogueReads.set(0);
        check(!TeacherRepository.discover(ctx,urls) && CachedNetwork.catalogueReads.get()==0,
            "unchanged catalogue reopened HTML or signalled a change");
        CachedNetwork.server=this::serve;
        String list=current+"cg.htm";
        String full=pages.get(list);
        pages.put(list,"<table></table><table class=inf><tr><td>"+full);
        Repository.Snapshot partial=Repository.refresh(ctx);
        check(!partial.groupsComplete && partial.retryWeeks.contains(NOW),"truncated group list considered complete");
        pages.put(list,full);
        check(Repository.refresh(ctx).groupsComplete,"repaired group list not recovered");
        System.out.println("PASS: identical HTML is reused only for the correct catalogue URL and date; truncated list retried");
    }
    void bells()throws Exception{
        ScheduleStore store=ScheduleStore.get(ctx);
        Bells.Image old=Repository.read(ctx).bells;
        File original=store.image(old.fingerprint);
        Files.write(original.toPath(),new byte[0]);
        Repository.Snapshot refreshed=Repository.refresh(ctx);
        check(!refreshed.retryBells && original.length()==pages.get(BELLS).length(),"manual check did not repair image");
        Files.write(original.toPath(),new byte[(int)original.length()]);
        store.failedImage(refreshed.bells);
        CachedNetwork.server=OptimizationTest::unchanged;
        refreshed=Repository.refresh(ctx);
        check(!refreshed.retryBells && Files.readString(original.toPath()).equals("image"),"304 did not repair after failed decode");
        store.failedImage(old);
        check(Repository.read(ctx).bells==refreshed.bells,"old decoder invalidated new image");
        System.out.println("PASS: restore truncated or undecodable image on HTTP 200 and 304");
    }
    void damagedGroup()throws Exception{
        ScheduleStore store=ScheduleStore.get(ctx);
        store.rows.write(Map.of("group/"+GROUP,Map.of("broken",new byte[]{0,1,2})));
        for(int i=0;i<5;i++)store.group("other"+i);
        Repository.Snapshot intact=Repository.read(ctx);
        check(intact.weeks.size()==1 && intact.due(),"healthy data must be readable and repair due");
        calls.clear();
        check(Repository.refresh(ctx).retryAt==0 && calls.contains(current+"cg1.htm"),"manual sync did not reach network");
        System.out.println("PASS: isolated unreadable week and refreshed remaining schedule");
    }
    void pastRetry()throws Exception{
        LocalDate past=NOW.minusWeeks(1);
        addWeek(past);
        String oldUrl=base(past)+"cg1.htm";
        String valid=pages.remove(oldUrl);
        Repository.Snapshot partial=Repository.refresh(ctx,GROUP,past,null,null);
        check(partial.retryAt>0 && partial.retryWeeks.contains(past),"old week absent from retry plan");
        pages.put(oldUrl,valid);
        calls.clear();
        Repository.Snapshot recovered=Repository.automatic(ctx,GROUP,null,null,null);
        check(recovered.retryAt==0 && calls.contains(oldUrl) && recovered.weeks.size()==2,"past week silently skipped");
        pages.put(base(past)+"cg.htm",pages.get(base(past)+"cg.htm")+"<a href='cg2.htm'>2Б1</a>");
        Repository.Snapshot all=Repository.refresh(ctx,GROUP,past,null,null);
        check(all.groupsComplete && all.groups.contains("2Б1"),"full list missing groups");
        pages.remove(base(past)+"cg.htm");
        partial=Repository.refresh(ctx,GROUP,past,null,null);
        check(!partial.groupsComplete && partial.groups.contains(GROUP),"partial group list treated as complete");
        System.out.println("PASS: retry past publication without a selected date; partial group catalogue identified");
    }

    void overlapping()throws Exception{
        CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
        CachedNetwork.server=url->{
            if(url.endsWith("cg1.htm")){started.countDown();waitOn(release);}
            return serve(url);
        };
        FutureTask<Repository.Snapshot> auto=new FutureTask<>(()->Repository.automatic(ctx,GROUP,NOW,null,null));
        FutureTask<Repository.Snapshot> manual=new FutureTask<>(()->Repository.refresh(ctx));
        Thread a=new Thread(auto),m=new Thread(manual);
        a.start();
        try{
            check(started.await(5,TimeUnit.SECONDS),"automatic check not started");
            m.start();
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(m.getState()!=Thread.State.WAITING && System.nanoTime()<until)Thread.sleep(1);
            check(m.getState()==Thread.State.WAITING,"manual subscriber did not attach");
        }finally{release.countDown();}
        check(auto.get(5,TimeUnit.SECONDS)==manual.get(5,TimeUnit.SECONDS),"duplicate jobs");
        check(calls.size()==5 && new HashSet<>(calls).size()==5,"manual coverage or duplicate requests: "+calls);
        System.out.println("PASS: automatic + manual performs all 5 requests exactly once");
    }
    void clockCorrection()throws Exception{
        ScheduleStore store=ScheduleStore.get(ctx);
        Repository.Snapshot future=Repository.read(ctx);
        long now=System.currentTimeMillis();
        future.checked=now+3*Repository.DAY;
        check(future.due(),"clock moved back, group frozen");
        future.retryAt=now+30000;
        check(!future.due(),"normal retry delay ignored");
        future.retryAt=now+2*Repository.DAY;
        check(future.due(),"clock moved back, retry frozen");
        Teachers.Schedule previous=TeacherRepository.refreshOne(ctx,ID,true).schedules.get(ID);
        Teachers.Schedule teacher=new Teachers.Schedule();teacher.weeks.addAll(previous.weeks);teacher.checked=future.checked;
        store.saveTeacher(ID,teacher,null);
        calls.clear();
        TeacherRepository.refreshOne(ctx,ID,false);
        check(calls.size()==1,"teacher frozen after clock correction");
        System.out.println("PASS: clock rollback cannot freeze refreshes or suppress a retry indefinitely");
    }
    void cancellation()throws Exception{
        CountDownLatch start=new CountDownLatch(1),release=new CountDownLatch(1);
        CachedNetwork.server=url->{
            if(url.endsWith("cg1.htm")){start.countDown();waitOn(release);}
            return serve(url);
        };
        FutureTask<Repository.Snapshot> foreground=new FutureTask<>(()->Repository.refresh(ctx));
        FutureTask<Repository.Snapshot> background=new FutureTask<>(()->Repository.automatic(ctx,GROUP,NOW,null,null));
        Thread a=new Thread(foreground),b=new Thread(background);
        a.start();
        try{
            check(start.await(5,TimeUnit.SECONDS),"foreground not started");
            b.start();
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(b.getState()!=Thread.State.WAITING && System.nanoTime()<until)Thread.sleep(1);
            check(b.getState()==Thread.State.WAITING,"second subscriber not attached");
            foreground.cancel(true);
            a.join(2000);
            check(!a.isAlive() && !background.isDone(),"cancelling one subscriber stopped the other");
        }finally{release.countDown();}
        Repository.Snapshot done=background.get(5,TimeUnit.SECONDS);
        check(done.retryAt==0 && calls.size()==5,"partially cancelled flight was repeated or discarded");
        CountDownLatch entered=new CountDownLatch(1),stopped=new CountDownLatch(1);
        CachedNetwork.server=url->{
            if(url.endsWith("cg1.htm")){
                entered.countDown();
                try{waitOn(new CountDownLatch(1));}
                catch(InterruptedIOException interrupted){stopped.countDown();throw interrupted;}
            }
            return serve(url);
        };
        FutureTask<Repository.Snapshot> last=new FutureTask<>(()->Repository.refresh(ctx));
        Thread only=new Thread(last);only.start();
        check(entered.await(5,TimeUnit.SECONDS),"last request not started");
        last.cancel(true);
        check(stopped.await(5,TimeUnit.SECONDS),"last subscriber did not stop pending work");
        Workers.refresh.submit(()->{}).get(5,TimeUnit.SECONDS);
        Repository.Snapshot saved=Repository.read(ctx);
        check(saved.retryAt==0 && saved.checked==done.checked && saved.weeks.size()==1,"cancellation reported as failure");
        CachedNetwork.server=this::serve;
        check(Repository.refresh(ctx).retryAt==0,"cancelled work stuck in coordinator");
        System.out.println("PASS: one subscriber may detach, last cancellation interrupts workers without backoff");
    }
    public static void main(String[] args)throws Exception{
        new SyncRecoveryTest().catalogueMapping();
        new SyncRecoveryTest().sharedCatalogue();
        new SyncRecoveryTest().retryFailedTeacherWrite();
        new SyncRecoveryTest().interruptedPartialUpdate();
        new SyncRecoveryTest().interruptedTeacherPreview();
        new SyncRecoveryTest().pages();
        new SyncRecoveryTest().shortWeek();
        new SyncRecoveryTest().ownerAndRetry();
        new SyncRecoveryTest().firstVisitFailure();
        new SyncRecoveryTest().bells();
        new SyncRecoveryTest().damagedGroup();
        new SyncRecoveryTest().pastRetry();
        new SyncRecoveryTest().overlapping();
        new SyncRecoveryTest().cancellation();
        new SyncRecoveryTest().clockCorrection();
    }
}
