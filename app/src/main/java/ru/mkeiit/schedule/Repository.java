package ru.mkeiit.schedule;

import android.content.Context;
import java.io.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class Repository {
    public static final long DAY=24L*60*60*1000;
    static final long MAX_RETRY=3600000L;
    // Persisted wall-clock times can be in the future after the user fixes the clock.
    static boolean fresh(long checked,long now){
        return checked>0 && checked<=now && now-checked<DAY;
    }
    public static class Snapshot implements Serializable {
        private static final long serialVersionUID=1L;
        public long checked, retryAt, weeksAttempted;
        public int failures;
        public boolean retryBells,retryCatalogue,retryTeachers;
        public Set<LocalDate> retryWeeks=new HashSet<>();
        // A failed SQLite transaction cannot persist a per-teacher error.
        // Keep its IDs with the refresh status so a restart can still retry it.
        Set<String> retryTeacherIds;
        public boolean due(){
            long now=System.currentTimeMillis();
            if(retryAt>0)return now>=retryAt || retryAt-now>MAX_RETRY;
            return weeks.isEmpty() || bells==null || !fresh(checked,now);
        }
        // A partial catalogue may add newly discovered groups, never remove known groups.
        public transient Set<String> groups=Collections.emptySet();
        public transient boolean groupsComplete;
        public List<Timetable.Week> weeks=new ArrayList<>();
        public Bells.Image bells;
        public String bellsError,syncMessage;
    }
    static File scheduleFile(File dir,String group){
        // Original filenames are required for lazy migration from version 1.34.
        String filename=Timetable.DEFAULT_GROUP.equals(group) ? "schedule.bin"
            : "schedule-"+UUID.nameUUIDFromBytes(group.getBytes(java.nio.charset.StandardCharsets.UTF_8))+".bin";
        return new File(dir,filename);
    }
    public static Snapshot read(Context context){return read(context,Timetable.DEFAULT_GROUP);}
    public static Snapshot read(Context context,String group){
        try{return ScheduleStore.get(context).group(group);}
        catch(IOException|RuntimeException e){Snapshot failed=new Snapshot();backoff(failed);return failed;}
    }
    static Snapshot copy(Snapshot data){
        Snapshot result=new Snapshot();result.checked=data.checked;result.weeks=new ArrayList<>(data.weeks);
        result.weeksAttempted=data.weeksAttempted;result.retryAt=data.retryAt;result.failures=data.failures;
        result.retryCatalogue=data.retryCatalogue;result.retryBells=data.retryBells;result.retryTeachers=data.retryTeachers;
        if(data.retryWeeks!=null)result.retryWeeks.addAll(data.retryWeeks);
        if(data.retryTeacherIds!=null)result.retryTeacherIds=new HashSet<>(data.retryTeacherIds);
        result.bells=data.bells;result.bellsError=data.bellsError;result.syncMessage=data.syncMessage;return result;
    }
    private static Timetable.Week oldWeek(Snapshot old,LocalDate start){
        for(Timetable.Week week:old.weeks)if(start.equals(week.start)
                || week.start==null && Timetable.inWeek(week.days,start))return week;
        return null;
    }
    private interface Publication {}
    private static final class BellResult implements Publication {Bells.Image image;}
    private static final class WeekResult implements Publication {
        Set<String> groups=Collections.emptySet();
        LocalDate start;Timetable.Week week;boolean changed;Exception error;
    }
    private static void loadGroupWeek(Context context,String group,WeekResult item,Navigation nav,
            Snapshot old,boolean retry,Coverage checked)throws IOException{
        LocalDate start=item.start;
        item.groups=nav.groups.keySet();
        String url=nav.groups.get(group);
        if(url==null)throw new IOException("Группа "+group+" не найдена на сайте");
        Timetable.Week cached=oldWeek(old,start);
        // Only reuse a validated model for the same URL. Compare lessons by week even after a URL change.
        boolean reusable=cached!=null && start.equals(cached.start) && url.equals(cached.url);
        if(reusable && (checked.weeks.contains(url) || retry && !old.retryWeeks.contains(start))){item.week=cached;return;}
        String known=reusable?cached.fingerprint:null;
        ConditionalHttpCache.Resource resource=CachedNetwork.fetch(context,url,3*1024*1024,known);
        if(resource.fingerprint.equals(known))item.week=cached;
        else{
            item.week=resource.parse(page->{
                Timetable.requireTableEnd(page.bytes);
                return Timetable.parse(CachedNetwork.document(page,url),url,group,start);
            });
            item.week.fingerprint=resource.fingerprint;
            if(Timetable.sameDays(cached,item.week))item.week.days=cached.days;else item.changed=true;
        }
        checked.weeks.add(url);
    }
    private static void replaceWeek(Snapshot snapshot,LocalDate start,Timetable.Week week){
        for(Iterator<Timetable.Week> it=snapshot.weeks.iterator();it.hasNext();){
            Timetable.Week existing=it.next();
            if(existing.url.equals(week.url) || start.equals(existing.start)
                || existing.start==null && Timetable.inWeek(existing.days,start))it.remove();
        }
        snapshot.weeks.add(week);
    }
    public static Snapshot refresh(Context context)throws IOException{return refresh(context,null,null,null);}
    public static Snapshot refresh(Context context,Consumer<Snapshot> progress)throws IOException{return refresh(context,null,progress,null);}
    public static Snapshot refresh(Context context,LocalDate preferred,Consumer<Snapshot> progress,Consumer<Teachers.State> teacherProgress)throws IOException{
        return refresh(context,Timetable.DEFAULT_GROUP,preferred,progress,teacherProgress);
    }
    public static Snapshot refresh(Context context,String group,LocalDate preferred,Consumer<Snapshot> progress,Consumer<Teachers.State> teacherProgress)throws IOException{
        return RefreshCoordinator.run(context,group,preferred,progress,teacherProgress,false);
    }
    static Snapshot automatic(Context c,String group,LocalDate preferred,Consumer<Snapshot> progress,Consumer<Teachers.State> teachers)throws IOException{
        return RefreshCoordinator.run(c,group,preferred,progress,teachers,true);
    }
    static long retryDelay(int failures){
        return Math.min(MAX_RETRY,30000L<<(Math.min(8,Math.max(1,failures))-1));
    }
    private static void backoff(Snapshot s){
        s.failures=Math.min(8,s.failures+1);
        s.retryAt=System.currentTimeMillis()+retryDelay(s.failures);
    }
    /** Shared only within a single overlapping automatic/manual refresh. Does not retain response bodies. */
    static final class Coverage {
        final Map<String,Navigation> indexes=new ConcurrentHashMap<>();
        final Set<String> weeks=ConcurrentHashMap.newKeySet();
        final Set<String> changes=new LinkedHashSet<>();
        Map<LocalDate,String> teacherIndexes;
        String bellUrl;
        boolean visited;
    }
    private static Bells.Image fetchBells(Context context,Navigation index,Bells.Image previous)throws IOException{
        String known=previous==null?null:previous.fingerprint;
        ConditionalHttpCache.Resource image=CachedNetwork.fetch(context,index.bellUrl,8*1024*1024,known);
        Bells.Image bells=new Bells.Image();
        bells.title=index.bellTitle;bells.url=index.bellUrl;bells.fingerprint=image.fingerprint;
        if(!image.fingerprint.equals(known)){
            try{BellBitmap.validate(image.bytes);}
            catch(IOException|IllegalArgumentException e){image.reject();throw e;}
            bells.bytes=image.bytes;
        }
        bells.checked=System.currentTimeMillis();
        return bells;
    }
    // The catalogue depends on the navigation pages, not on the much larger
    // individual group timetables. Wait on a separate executor, never in the
    // pool that downloads either kind of page.
    private static final class TeacherUpdate {
        final CountDownLatch ready;
        final TreeMap<LocalDate,String> indexes=new TreeMap<>();
        final TeacherRepository.CatalogueRequests pages;
        boolean incomplete,changed;
        TeacherUpdate(int n,TeacherRepository.CatalogueRequests pages){
            ready=new CountDownLatch(n);this.pages=pages;
        }
        synchronized void found(LocalDate day,String url){
            if(url==null)incomplete=true;
            else{
                indexes.put(day,url);
                if(!incomplete && pages!=null)pages.start(day,url);
            }
            ready.countDown();
        }
        TeacherRepository.RefreshResult run(Context context,boolean catalogue,boolean retry,Set<String> ids,
                boolean previousError,Coverage checked,RefreshCoordinator.Listeners progress)throws IOException,InterruptedException{
            if(catalogue){
                ready.await();
                if(!incomplete && !indexes.equals(checked.teacherIndexes))try{
                    changed=pages==null?TeacherRepository.discover(context,indexes):TeacherRepository.discover(pages,indexes);
                    checked.teacherIndexes=indexes;checked.visited=false;
                    if(changed || previousError)progress.teachers(context);
                }catch(IOException e){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    incomplete=true;
                }
            }
            if(pages!=null)pages.close();
            if(checked.visited)return new TeacherRepository.RefreshResult();
            return TeacherRepository.refreshVisited(context,retry && !catalogue,ids,()->progress.teachers(context),progress.selection);
        }
    }
    private static Navigation weekIndex(Context context,String url,LocalDate start,boolean reuse,
            Coverage checked,TeacherUpdate teachers)throws IOException{
        Navigation nav=null;
        try{
            nav=Navigation.load(context,url,reuse,checked.indexes);
            return nav;
        }finally{
            if(teachers!=null)teachers.found(start,nav==null?null:nav.teacherUrl);
        }
    }
    private static void startIndexes(List<FutureTask<Navigation>> ahead,List<Future<?>> jobs){
        if(ahead.isEmpty())return;
        AtomicInteger cursor=new AtomicInteger();
        for(int worker=0;worker<Math.min(Workers.TEACHER_WORKERS,ahead.size());worker++){
            jobs.add(Workers.teachers.submit(()->{
                int next;
                while(!Thread.currentThread().isInterrupted() && (next=cursor.getAndIncrement())<ahead.size())
                    ahead.get(next).run();
            }));
        }
    }
    static Snapshot doRefresh(Context context,String group,LocalDate preferred,RefreshCoordinator.Listeners progress,boolean automatic,Coverage checked)throws IOException{
        ScheduleStore store=ScheduleStore.get(context);
        Snapshot old=store.group(group),result=copy(old);
        result.syncMessage=null;
        result.groups=new LinkedHashSet<>();
        boolean retry=automatic && old.retryAt>0 && fresh(old.weeksAttempted,System.currentTimeMillis())
            && (old.retryCatalogue || old.retryTeachers || old.retryBells || !old.retryWeeks.isEmpty());
        List<Future<?>> jobs=new ArrayList<>();
        List<FutureTask<Navigation>> ahead=new ArrayList<>();
        TeacherRepository.CatalogueRequests pages=null;
        try{
            // A network read may ignore interruption. Keep the serial coordinator
            // free to move to another group that already has valid offline links.
            Future<Navigation> source=Workers.weeks.submit(()->Navigation.load(context,Timetable.SOURCE,
                automatic && !old.retryBells && !old.retryCatalogue,checked.indexes));
            jobs.add(source);
            Navigation index=await(source);
            TreeMap<LocalDate,String> links=index.weeks;
            LocalDate monday=LocalDate.now(java.time.ZoneId.of("Europe/Moscow")).with(java.time.DayOfWeek.MONDAY);
            List<LocalDate> ordered=RefreshOrder.weeks(links,monday,preferred);
            boolean retired=false;
            for(LocalDate missed:old.retryWeeks){
                if(!links.containsKey(missed))retired=true;
                else if(!ordered.contains(missed))ordered.add(missed);
            }
            // Partial publications may outlive this job. Preserve the previous
            // retry state until we can replace it with a completed check.
            long attempted=retry?old.weeksAttempted:System.currentTimeMillis();
            Set<LocalDate> missedWeeks=new HashSet<>();
            Set<String> changes=checked.changes;
            boolean groupChanged=false;
            Teachers.State catalogue=TeacherRepository.read(context);
            boolean checkBells=old.bells==null || old.retryBells || !Objects.equals(index.bellUrl,old.bells.url)
                || !Objects.equals(index.bellTitle,old.bells.title)
                || ((!automatic || !fresh(old.bells.checked,System.currentTimeMillis())) && checked.bellUrl==null);
            boolean checkTeachers=!automatic || old.retryCatalogue || catalogue.entries.isEmpty() || !fresh(catalogue.checked,System.currentTimeMillis());
            // Drain both pools in completion order so neither the selected week
            // nor the bell image waits for unrelated slow downloads.
            BlockingQueue<Future<Publication>> ready=new LinkedBlockingQueue<>();
            if(checkBells){
                CompletionService<Publication> images=new ExecutorCompletionService<>(Workers.bells,ready);
                jobs.add(images.submit(()->{
                    BellResult image=new BellResult();
                    if(index.bellUrl!=null)try{
                        Bells.Image download=fetchBells(context,index,old.bells);
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                        image.image=store.saveImage(download);
                    }catch(IOException|IllegalArgumentException e){
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    }
                    return image;
                }));
            }
            // Do not prefetch twice if a manual check joined an automatic one.
            if(checkTeachers && checked.teacherIndexes==null)
                pages=new TeacherRepository.CatalogueRequests(context,catalogue);
            TeacherUpdate teachers=new TeacherUpdate(ordered.size(),pages);
            CompletionService<Publication> completion=new ExecutorCompletionService<>(Workers.weeks,ready);
            // Fetch links for later weeks even if the first three timetables are
            // slow. Workers pull from this list without filling the executor queue.
            if(checkTeachers){
                for(int i=Workers.GROUP_WORKERS;i<ordered.size();i++){
                    LocalDate day=ordered.get(i);
                    boolean reuse=automatic && !old.retryCatalogue && !old.retryWeeks.contains(day);
                    ahead.add(new FutureTask<>(()->weekIndex(context,links.get(day),day,reuse,checked,teachers)));
                }
            }
            Future<TeacherRepository.RefreshResult> visits=null;
            boolean bellChanged=false,bellFailed=false;
            TreeMap<LocalDate,Set<String>> groupIndexes=new TreeMap<>();
            int publications=ordered.size()+(checkBells?1:0);
            int submitted=0,active=0;
            for(int i=0;i<publications;i++){
                while(submitted<ordered.size() && active<Workers.GROUP_WORKERS){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    int position=submitted++;
                    LocalDate start=ordered.get(position);
                    String indexUrl=links.get(start);
                    boolean reuse=automatic && !old.retryCatalogue && !old.retryWeeks.contains(start);
                    FutureTask<Navigation> preloaded=checkTeachers && position>=Workers.GROUP_WORKERS
                        ?ahead.get(position-Workers.GROUP_WORKERS):null;
                    jobs.add(completion.submit(()->{
                        WeekResult item=new WeekResult();item.start=start;
                        try{
                            // If catalogue work is blocked, the group can claim its
                            // index itself. FutureTask runs the shared lookup only once.
                            if(preloaded!=null)preloaded.run();
                            Navigation nav=preloaded!=null?await(preloaded):
                                weekIndex(context,indexUrl,start,reuse,checked,checkTeachers?teachers:null);
                            loadGroupWeek(context,group,item,nav,old,retry,checked);
                        }catch(IOException|IllegalArgumentException|java.time.DateTimeException e){item.error=e;}
                        return item;
                    }));
                    active++;
                }
                if(i==0){
                    startIndexes(ahead,jobs);
                    if(checkTeachers || old.retryTeachers){
                        visits=Workers.visits.submit(()->teachers.run(context,checkTeachers,retry,old.retryTeacherIds,
                            !catalogue.error.isEmpty(),checked,progress));
                        jobs.add(visits);
                    }
                }
                Future<Publication> completed=ready.take();
                jobs.remove(completed);
                Publication publication=await(completed);
                if(publication instanceof BellResult){
                    Bells.Image image=((BellResult)publication).image;
                    if(image==null){
                        result.bellsError="Не удалось проверить звонки. Сохранённое изображение остаётся доступным.";
                        bellFailed=true;
                    }else{
                        result.bells=image;result.bellsError=null;checked.bellUrl=index.bellUrl;
                        bellChanged=old.bells==null || !image.fingerprint.equals(old.bells.fingerprint);
                        if(bellChanged || !Objects.equals(old.bells.title,image.title) || old.bellsError!=null)progress.group(result);
                    }
                    continue;
                }
                active--;
                WeekResult item=(WeekResult)publication;
                if(!item.groups.isEmpty())groupIndexes.put(item.start,item.groups);
                if(item.error!=null || item.week==null){missedWeeks.add(item.start);continue;}
                Timetable.Week existing=oldWeek(result,item.start);
                if(existing==item.week)continue;
                replaceWeek(result,item.start,item.week);groupChanged|=item.changed;
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                store.saveGroup(group,result,false);
                if(item.changed)progress.group(result);
            }
            result.weeksAttempted=attempted;result.retryWeeks=missedWeeks;
            result.retryCatalogue=false;result.retryTeachers=false;result.retryTeacherIds=null;
            for(Set<String> names:groupIndexes.values())result.groups.addAll(names);
            result.groupsComplete=groupIndexes.size()==ordered.size();
            if(groupChanged)changes.add("расписание "+group);
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            result.retryBells=bellFailed;
            if(visits!=null){
                TeacherRepository.RefreshResult updated=await(visits);
                result.retryCatalogue=teachers.incomplete;
                if(teachers.changed)changes.add("список преподавателей");
                result.retryTeachers=updated.failed>0;
                result.retryTeacherIds=updated.failedIds;
                checked.visited=!result.retryTeachers && !result.retryCatalogue && checkTeachers;
                if(updated.changed>0)changes.add("расписания преподавателей: "+updated.changed);
            }
            if(bellChanged)changes.add("звонки");
            boolean partial=!result.retryWeeks.isEmpty() || result.retryBells || result.retryCatalogue || result.retryTeachers;
            if(partial)backoff(result);
            else{result.checked=System.currentTimeMillis();result.failures=0;result.retryAt=0;}
            result.syncMessage=changes.isEmpty()?"Изменений нет":"Обновлено: "+String.join(", ",changes);
            if(partial)result.syncMessage=changes.isEmpty()?"Не всё удалось проверить. Сохранённые данные доступны.":result.syncMessage+". Не всё удалось проверить.";
            if(retired)result.syncMessage+="\nРанее недоступная неделя снята с публикации";
            store.saveGroup(group,result,true);
            return result;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        catch(IllegalArgumentException|IOException e){
            if(!Thread.currentThread().isInterrupted()){
                Snapshot saved=store.group(group);backoff(saved);store.saveGroup(group,saved,true);
            }
            throw new IOException(e);
        }finally{
            if(pages!=null)pages.close();
            // Cancel pending lookups before interrupting their readers. A socket
            // may consume the interrupt, but a cancelled FutureTask cannot restart.
            for(int i=ahead.size()-1;i>=0;i--)ahead.get(i).cancel(true);
            for(Future<?> job:jobs)job.cancel(true);
        }
    }
    static <T> T await(Future<T> future)throws IOException{
        try{return future.get();}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        catch(ExecutionException e){throw new IOException(e.getCause());}
    }
}
