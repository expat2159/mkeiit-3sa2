package ru.mkeiit.schedule;

import android.content.Context;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Network calls never hold the store lock. Independent visits merge at commit time. */
public final class TeacherRepository {
    private static final KeyedLocks locks=new KeyedLocks();
    public static Teachers.State read(Context context){return read(context,null);}
    static Teachers.State read(Context context,String id){
        try{return ScheduleStore.get(context).teacher(id);}
        catch(IOException|RuntimeException e){
            Teachers.State failed=new Teachers.State();
            failed.error="Не удалось прочитать сохранённое расписание.";
            return failed;
        }
    }
    // Futures retain only the extracted entries. One slow request should not
    // keep the downloaded HTML of every other publication alive.
    private static final class CataloguePage {
        final String fingerprint;
        final LocalDate parsedFor;
        final List<Teachers.Entry> entries;
        CataloguePage(String hash,LocalDate day,List<Teachers.Entry> parsed){
            fingerprint=hash;parsedFor=day;entries=parsed;
        }
    }
    private static CataloguePage loadPage(Context context,String url,LocalDate first,String known)throws IOException{
        ConditionalHttpCache.Resource page=CachedNetwork.fetch(context,url,3*1024*1024,known);
        if(page.fingerprint.equals(known))return new CataloguePage(known,first,null);
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        return page.parse(resource->{
            Timetable.requireTableEnd(resource.bytes);
            return new CataloguePage(resource.fingerprint,first,Teachers.entries(CachedNetwork.document(resource,url),first));
        });
    }
    /** Partial navigation may start work, but only a complete index may be committed. */
    static final class CatalogueRequests implements AutoCloseable {
        final Context context;
        final Teachers.State initial;
        private Map<String,Future<CataloguePage>> requests=new HashMap<>();
        private final Deque<FutureTask<CataloguePage>> waiting=new ArrayDeque<>();
        private int active;
        CatalogueRequests(Context context,Teachers.State initial){
            this.context=context;this.initial=initial;
        }
        synchronized void start(LocalDate day,String url){
            if(requests==null || requests.containsKey(url))return;
            String known=!initial.entries.isEmpty() && url.equals(initial.catalogueUrls.get(day))
                ?initial.catalogueHashes.get(url):null;
            FutureTask<CataloguePage> task=new FutureTask<CataloguePage>(()->loadPage(context,url,day,known)){
                @Override protected void done(){next();}
            };
            requests.put(url,task);
            // Do not fill the shared pool with speculative pages. Closing an
            // incomplete index discards the backlog before it reaches a worker.
            if(active<Workers.TEACHER_WORKERS){active++;Workers.teachers.execute(task);}
            else waiting.addLast(task);
        }
        private synchronized void next(){
            if(requests==null)return;
            if(waiting.isEmpty())active--;
            else Workers.teachers.execute(waiting.removeFirst());
        }
        // Called after the last navigation task. Do not hold this monitor while
        // waiting for HTTP, since a cancelled refresh may close the batch.
        synchronized Map<String,Future<CataloguePage>> pending()throws InterruptedIOException{
            if(requests==null)throw new InterruptedIOException();
            return requests;
        }
        @Override public synchronized void close(){
            if(requests==null)return;
            Map<String,Future<CataloguePage>> cancelled=requests;
            requests=null;
            waiting.clear();
            for(Future<?> job:cancelled.values())job.cancel(true);
        }
    }

    public static boolean discover(Context context,Map<LocalDate,String> urls)throws IOException{
        Teachers.State initial=ScheduleStore.get(context).teacher(null);
        try(CatalogueRequests batch=new CatalogueRequests(context,initial)){
            // If all dates are already known, prioritize new mappings so a shared
            // address is parsed just once for all of its new publication dates.
            urls.forEach((day,url)->{if(!url.equals(initial.catalogueUrls.get(day)))batch.start(day,url);});
            return discover(batch,urls);
        }
    }

    static boolean discover(CatalogueRequests batch,Map<LocalDate,String> urls)throws IOException{
        ScheduleStore store=ScheduleStore.get(batch.context);
        Teachers.State initial=batch.initial;
        try{
            if(urls.isEmpty())throw new IOException("Не найдены ссылки на списки преподавателей");
            urls.forEach(batch::start);
            HashMap<String,String> hashes=new HashMap<>();
            Map<String,CataloguePage> pages=new HashMap<>();
            for(Map.Entry<String,Future<CataloguePage>> request:batch.pending().entrySet()){
                CataloguePage page=Repository.await(request.getValue());
                pages.put(request.getKey(),page);
                hashes.put(request.getKey(),page.fingerprint);
            }
            boolean unchanged=urls.equals(initial.catalogueUrls) && hashes.equals(initial.catalogueHashes);
            LinkedHashMap<String,Teachers.Entry> entries=unchanged?initial.entries:merge(initial,urls,pages);
            if(entries.isEmpty())throw new IOException("Список преподавателей пуст");
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            synchronized(store){
                Teachers.State state=ScheduleStore.edit(store.forUpdate(null));
                boolean changed=!Teachers.sameEntries(state.entries,entries);
                if(changed)state.entries=entries;
                state.catalogueHashes=hashes;state.catalogueUrls=new HashMap<>(urls);
                state.checked=System.currentTimeMillis();state.error="";
                store.saveCatalogue(state);
                return changed;
            }
        }catch(IOException|IllegalArgumentException e){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            synchronized(store){
                Teachers.State state=ScheduleStore.edit(store.forUpdate(null));
                state.error="Не удалось проверить список преподавателей. Сохранённые данные доступны.";
                store.saveCatalogue(state);
            }
            throw new IOException(e);
        }
    }

    private static LinkedHashMap<String,Teachers.Entry> merge(Teachers.State initial,Map<LocalDate,String> urls,
            Map<String,CataloguePage> pages)throws IOException{
        LinkedHashMap<String,Teachers.Entry> result=new LinkedHashMap<>();
        for(Map.Entry<LocalDate,String> week:urls.entrySet()){
            String url=week.getValue();
            LocalDate day=week.getKey();
            CataloguePage page=pages.get(url);
            // A later index may share the same URL. Even on 304, use the day
            // whose entry was actually verified, not the newly assigned date.
            Collection<Teachers.Entry> list=page.entries!=null?page.entries:initial.entries.values();
            LocalDate source=page.parsedFor;
            for(Teachers.Entry entry:list){
                String address=entry.urls.get(source);
                if(address==null)continue;
                Teachers.Entry item=result.computeIfAbsent(entry.id,k->{
                    Teachers.Entry e=new Teachers.Entry();e.id=k;e.name=entry.name;return e;
                });
                if(!Teachers.sameName(item.name,entry.name))
                    throw new IOException("Одна ссылка принадлежит разным преподавателям");
                item.urls.put(day,address);
            }
        }
        return result;
    }

    private static boolean covers(Teachers.Schedule old,Teachers.Entry entry){
        if(old==null)return false;
        for(Map.Entry<LocalDate,String> day:entry.urls.entrySet()){
            Teachers.Week week=Teachers.publishedWeek(old,day.getKey(),entry.name);
            if(week==null || !day.getValue().equals(week.url))return false;
        }
        return true;
    }
    static boolean fresh(Teachers.State state,String id,long now){
        Teachers.Schedule saved=state.schedules.get(id);
        if(saved==null || !Repository.fresh(saved.checked,now) || state.errors.containsKey(id))return false;
        Teachers.Entry entry=state.entries.get(id);
        return entry!=null && covers(saved,entry);
    }
    public static Teachers.State refreshOne(Context c,String id,boolean force)throws IOException{
        return refreshOne(c,id,force,LocalDate.now(ZoneId.of("Europe/Moscow")),false);
    }
    static Teachers.State refreshOne(Context c,String id,boolean force,LocalDate preferred,boolean retry)throws IOException{
        return refreshOne(c,id,force,preferred,retry,null);
    }
    static Teachers.State refreshOne(Context c,String id,boolean force,LocalDate preferred,boolean retry,Consumer<Teachers.State> progress)throws IOException{
        refresh(c,id,force,preferred,retry,progress,null,true);
        return ScheduleStore.get(c).teacher(id);
    }
    // A null result means that the caller already has this exact week. Workers
    // never publish state or retain response buffers in completed futures.
    private static Teachers.Week downloadWeek(Context c,Teachers.Entry entry,LocalDate day,
            Teachers.Week cached,Map<String,String> cold,boolean retry,Teachers.Schedule old)throws IOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        String url=entry.urls.get(day);
        if(retry && cached!=null && url.equals(cached.url) && old.retryUrls!=null
                && !old.retryUrls.isEmpty() && !old.retryUrls.contains(url))return null;
        String known=cold!=null?cold.get(url):
            cached!=null && day.equals(cached.start) && url.equals(cached.url)?cached.fingerprint:null;
        ConditionalHttpCache.Resource page=CachedNetwork.fetch(c,url,3*1024*1024,known);
        if(page.fingerprint.equals(known))return null;
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        Teachers.Week week=page.parse(resource->{
            Timetable.requireTableEnd(resource.bytes);
            return Teachers.parse(CachedNetwork.document(resource,url),url,entry.name,day);
        });
        week.fingerprint=page.fingerprint;
        return week;
    }

    private static Future<Teachers.Week> startWeek(Context c,Teachers.Entry entry,LocalDate day,
            Teachers.Schedule old,Map<String,String> cold,boolean retry){
        Thread caller=Thread.currentThread();
        return Workers.teacherWeeks.submit(()->{
            if(caller.isInterrupted())throw new InterruptedIOException();
            return downloadWeek(c,entry,day,Teachers.publishedWeek(old,day,entry.name),cold,retry,old);
        });
    }

    private static boolean refresh(Context c,String id,boolean force,LocalDate preferred,boolean retry,
                                   Consumer<Teachers.State> progress,ScheduleStore.PendingChecks checks,boolean parallelWeeks)throws IOException{
        ScheduleStore store=ScheduleStore.get(c);
        long started=System.currentTimeMillis();
        try(KeyedLocks.Guard ignored=locks.acquire(id)){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            Teachers.Entry entry;Teachers.Schedule old;
            Map<String,String> cold=null;
            synchronized(store){
                if(checks!=null && !store.forUpdate(null).schedules.containsKey(id))cold=new HashMap<>();
                Teachers.State state=store.forUpdate(id,cold);
                if(cold!=null && cold.isEmpty())cold=null;
                entry=state.entries.get(id);
                if(entry==null)throw new IOException("Преподаватель отсутствует в опубликованном списке");
                old=state.schedules.get(id);
                long now=System.currentTimeMillis();
                if(!force && store.coolingDown(id,now))return false;
                if(!force && store.resumePreview(id,now))retry=true;
                if((!force || old!=null && old.checked>started) && fresh(state,id,now))return false;
                if(!state.visited.contains(id))store.saveTeacher(id,null,null);
            }
            List<LocalDate> order=new ArrayList<>(entry.urls.keySet());
            LocalDate first=entry.urls.floorKey(preferred);
            if(first!=null && !preferred.isAfter(first.plusDays(6))){order.remove(first);order.add(0,first);}
            Teachers.Schedule next=new Teachers.Schedule();
            boolean allReused=old!=null && order.size()==old.weeks.size();
            IOException problem=null;
            // The caller handles the selected week itself, even when obsolete
            // downloads ignore cancellation. Keep at most one extra batch ahead.
            Deque<Future<Teachers.Week>> requests=parallelWeeks && order.size()>1?new ArrayDeque<>():null;
            int submitted=1;
            try{
                for(int position=0;position<order.size();position++){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    while(requests!=null && submitted<order.size() && requests.size()<2*Workers.TEACHER_WEEK_WORKERS){
                        requests.addLast(startWeek(c,entry,order.get(submitted++),old,cold,retry));
                    }
                    LocalDate day=order.get(position);
                    String url=entry.urls.get(day);
                    Teachers.Week cached=Teachers.publishedWeek(old,day,entry.name);
                    Teachers.Week week=null;
                    IOException failed=null;
                    try{
                        week=requests!=null && position>0?Repository.await(requests.getFirst()):
                            downloadWeek(c,entry,day,cached,cold,retry,old);
                    }catch(IOException|IllegalArgumentException|DateTimeException e){
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                        failed=new IOException(e);
                    }
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    if(requests!=null && position>0)requests.removeFirst();
                    if(cold!=null){
                        if(week==null && failed==null)continue;
                        // A change or a failed request needs actual lessons. Restore the
                        // earlier verified weeks without downloading any of them again.
                        synchronized(store){old=store.forUpdate(id).schedules.get(id);}
                        if(old==null)throw new IOException("Сохранённое расписание изменилось");
                        for(LocalDate prior:order){
                            if(prior.equals(day))break;
                            Teachers.Week verified=Teachers.publishedWeek(old,prior,entry.name);
                            if(verified==null || !Objects.equals(verified.fingerprint,cold.get(entry.urls.get(prior))))
                                throw new IOException("Сохранённое расписание изменилось");
                            next.weeks.add(verified);
                        }
                        cached=Teachers.publishedWeek(old,day,entry.name);
                        cold=null;
                    }
                    if(failed!=null){
                        if(cached!=null)next.weeks.add(cached);
                        next.retryUrls.add(url);
                        problem=failed;
                        continue;
                    }
                    if(week==null)week=cached;
                    else{
                        allReused=false;
                        if(Teachers.sameDays(cached,week))week.days=cached.days;else next.lastChanged=true;
                    }
                    next.weeks.add(week);
                    if(progress!=null && order.size()>1 && position==0 && week!=cached){
                        // A storage error while publishing is distinct from a failed HTTP request.
                        Teachers.State published=null;
                        synchronized(store){
                            Teachers.State state=store.forUpdate(null);
                            Teachers.Entry latest=state.entries.get(id);
                            if(latest!=null && latest.name.equals(entry.name) && latest.urls.equals(entry.urls)){
                                Teachers.Schedule preview=new Teachers.Schedule();
                                preview.weeks.add(week);
                                // Old offline weeks remain visible. They are not a
                                // completed check if navigation cancels this request.
                                for(int i=1;i<order.size();i++)preview.retryUrls.add(entry.urls.get(order.get(i)));
                                if(old!=null){
                                    for(Teachers.Week saved:old.weeks)if(saved!=cached && Teachers.sameName(entry.name,saved.name))preview.weeks.add(saved);
                                }
                                store.saveTeacher(id,preview,null);
                                published=store.teacher(id);
                            }
                        }
                        if(published!=null)progress.accept(published);
                    }
                }
            }finally{
                if(requests!=null)for(Future<?> request:requests)request.cancel(true);
            }
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            // A preferred date changes request priority, not the order of the
            // published timetable. Keep the same list when every week was reused.
            if(allReused && problem==null)next.weeks=old.weeks;
            synchronized(store){
                Teachers.State state=store.forUpdate(null);
                Teachers.Entry current=state.entries.get(id);
                if(current==null || !entry.name.equals(current.name) || !entry.urls.equals(current.urls))
                    throw new IOException("Список преподавателей изменился во время проверки");
                if(cold!=null){
                    old=state.schedules.get(id);
                    if(old==null){
                        checks.add(new ScheduleStore.Check(current,System.currentTimeMillis()));
                        return false;
                    }
                    // A reader may have opened this teacher while the requests ran.
                    next.weeks=old.weeks;
                }
                next.checked=problem==null?System.currentTimeMillis():old==null?0:old.checked;
                if(checks!=null && problem==null && !state.errors.containsKey(id)){
                    checks.add(new ScheduleStore.Check(current,old,next));
                    return next.lastChanged;
                }
                store.saveTeacher(id,next.weeks.isEmpty()?old:next,problem==null?null:
                    "Не удалось обновить расписание преподавателя. Проверьте интернет или попробуйте позже.");
                if(problem!=null)throw problem;
                return next.lastChanged;
            }
        }
    }

    static final class Selection {
        final String id;
        final LocalDate day;
        Selection(String id,LocalDate day){this.id=id;this.day=day;}
    }

    public static class RefreshResult {
        public int changed,failed;
        Set<String> failedIds;
        private void recordFailure(String id){
            if(failedIds==null)failedIds=new HashSet<>();
            if(failedIds.add(id))failed++;
        }
    }
    public static RefreshResult refreshVisited(Context context){return refreshVisited(context,null);}
    public static RefreshResult refreshVisited(Context context,Consumer<Teachers.State> progress){
        return refreshVisited(context,progress,false);
    }
    static RefreshResult refreshVisited(Context context,Consumer<Teachers.State> progress,boolean retry){
        return refreshVisited(context,retry,null,progress==null?null:()->progress.accept(read(context)));
    }
    private static final long PROGRESS_INTERVAL=TimeUnit.MILLISECONDS.toNanos(50);
    static RefreshResult refreshVisited(Context context,boolean retry,Set<String> retryIds,Runnable publish){
        return refreshVisited(context,retry,retryIds,publish,null);
    }
    static RefreshResult refreshVisited(Context context,boolean retry,Set<String> retryIds,Runnable publish,Selection selection){
        RefreshResult result=new RefreshResult();
        Teachers.State initial=read(context);
        List<String> ids=new ArrayList<>(initial.visited.size());
        for(String id:initial.visited){
            if(!initial.entries.containsKey(id))continue;
            if(retry && !initial.errors.containsKey(id) && (retryIds==null || !retryIds.contains(id)))continue;
            ids.add(id);
        }
        // An open card may be the last item in a long visit history. A manual
        // check also covers a card opened offline before its first download.
        if(selection!=null && initial.entries.containsKey(selection.id)){
            if(ids.remove(selection.id) || !retry)ids.add(0,selection.id);
        }
        if(ids.isEmpty())return result;
        // A small retry can use spare capacity for weeks of the same teacher.
        // Larger batches already parallelize across different teachers.
        boolean parallelWeeks=ids.size()<Workers.TEACHER_WORKERS;
        int window=2*Workers.TEACHER_WORKERS;
        CompletionService<Boolean> completed=new ExecutorCompletionService<>(Workers.teachers);
        Map<Future<Boolean>,String> jobs=new IdentityHashMap<>(window);
        ScheduleStore.PendingChecks checks=ScheduleStore.get(context).new PendingChecks();
        LocalDate today=LocalDate.now(ZoneId.of("Europe/Moscow"));
        try{
            // Show the first changed timetable immediately, then combine bursts.
            // A timed poll flushes ready results even if the remaining server is slow.
            boolean pending=false;
            long last=0;
            int submitted=0;
            for(int i=0;i<ids.size();i++){
                // Keep one batch running and at most one more ready, so cancelling
                // a long history never leaves a queue of obsolete visits.
                while(submitted<ids.size() && jobs.size()<window){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                    String id=ids.get(submitted++);
                    if(selection!=null && id.equals(selection.id)){
                        // Publish the visible week directly, outside the background batch.
                        Consumer<Teachers.State> preview=publish==null?null:state->publish.run();
                        jobs.put(completed.submit(()->refresh(context,id,true,selection.day,retry,preview,null,true)),id);
                    }else jobs.put(completed.submit(()->refresh(context,id,true,today,retry,null,checks,parallelWeeks)),id);
                }
                Future<Boolean> next=null;
                if(pending){
                    long delay=PROGRESS_INTERVAL-(System.nanoTime()-last);
                    if(delay>0)next=completed.poll(delay,TimeUnit.NANOSECONDS);
                    if(next==null){
                        checks.flush();
                        if(publish!=null)publish.run();
                        last=System.nanoTime();pending=false;
                    }
                }
                if(next==null)next=completed.take();
                String id=jobs.remove(next);
                try{
                    if(next.get()){
                        result.changed++;
                        if(result.changed==1){
                            checks.flush();
                            if(publish!=null)publish.run();
                            last=System.nanoTime();
                        }else pending=true;
                    }
                }catch(ExecutionException e){result.recordFailure(id);}
            }
            checks.flush();
            for(String id:checks.failures)result.recordFailure(id);
            result.changed-=checks.unsavedChanges;
            if(publish!=null && (pending || result.failed>0))publish.run();
        }catch(InterruptedException e){Thread.currentThread().interrupt();result.failed++;}
        finally{
            for(Future<?> job:jobs.keySet())job.cancel(true);
            checks.close();
        }
        return result;
    }
}
