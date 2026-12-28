package ru.mkeiit.schedule;

import java.io.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static ru.mkeiit.schedule.RepositoryConcurrencyTest.*;
import static ru.mkeiit.schedule.SyncRecoveryTest.*;

/** The test server deliberately holds responses. Assertions depend on ordering, not speed. */
public class ParallelRefreshTest {
    private static SyncRecoveryTest site(int count)throws Exception{
        SyncRecoveryTest site=new SyncRecoveryTest();
        for(int i=1;i<count;i++)site.addWeek(NOW.plusWeeks(i));
        check(Repository.refresh(site.ctx).retryAt==0,"seed failed");
        site.calls.clear();
        return site;
    }

    static void weeks(boolean visited)throws Exception{
        SyncRecoveryTest site=site(3);
        if(visited){
            TeacherRepository.refreshOne(site.ctx,ID,true);
            site.calls.clear();
        }
        LocalDate preferred=NOW.plusWeeks(2);
        CountDownLatch requests=new CountDownLatch(3),release=new CountDownLatch(1);
        CountDownLatch preview=new CountDownLatch(1);
        CachedNetwork.server=url->{
            requests.countDown();
            waitOn(requests);
            if(!url.equals(base(preferred)+ID))waitOn(release);
            return site.serve(url);
        };
        ExecutorService callers=Executors.newSingleThreadExecutor();
        try{
            Future<?> work=callers.submit(()->{
                if(visited)check(TeacherRepository.refreshVisited(site.ctx).failed==0,"visited refresh failed");
                else TeacherRepository.refreshOne(site.ctx,ID,false,preferred,false,state->{
                    Teachers.Schedule partial=state.schedules.get(ID);
                    check(Teachers.week(partial,preferred)!=null,"wrong preview");
                    check(partial.checked==0,"prematurely completed");
                    preview.countDown();
                });
                return null;
            });
            check(requests.await(3,TimeUnit.SECONDS),"weeks of a single teacher run serially");
            if(!visited)check(preview.await(3,TimeUnit.SECONDS),"selected week blocked by other weeks");
            check(!work.isDone(),"refresh completed before all responses");
            release.countDown();
            work.get(5,TimeUnit.SECONDS);
            Teachers.Schedule result=TeacherRepository.read(site.ctx,ID).schedules.get(ID);
            check(result.weeks.size()==3 && result.checked>0 && result.retryUrls.isEmpty(),"missing final weeks");
            check(site.calls.size()==3 && new HashSet<>(site.calls).size()==3,"duplicate requests");
        }finally{release.countDown();callers.shutdownNow();}
    }

    static void indexes()throws Exception{
        SyncRecoveryTest site=new SyncRecoveryTest();
        for(int i=1;i<5;i++)site.addWeek(NOW.plusWeeks(i));
        CountDownLatch slow=new CountDownLatch(3),release=new CountDownLatch(1),catalogue=new CountDownLatch(1);
        CachedNetwork.server=url->{
            if(url.endsWith("cg1.htm")){slow.countDown();waitOn(release);}
            return site.serve(url);
        };
        ExecutorService callers=Executors.newSingleThreadExecutor();
        try{
            Future<Repository.Snapshot> job=callers.submit(()->Repository.refresh(site.ctx,NOW,null,state->{
                if(state.entries.get(ID).urls.size()==5)catalogue.countDown();
            }));
            check(slow.await(3,TimeUnit.SECONDS),"group checks no longer overlap");
            check(catalogue.await(3,TimeUnit.SECONDS),"group downloads blocked remaining indexes and catalogue");
            check(!job.isDone(),"did not wait for blocked groups");
            release.countDown();
            Repository.Snapshot result=job.get(5,TimeUnit.SECONDS);
            check(result.weeks.size()==5 && result.retryAt==0,"missing group weeks");
            check(site.calls.size()==17 && new HashSet<>(site.calls).size()==17,"duplicate downloads "+site.calls);
        }finally{release.countDown();callers.shutdownNow();}
    }

    static void switchTeacher()throws Exception{
        SyncRecoveryTest site=site(3);
        String other="cp2.htm",name="Петров П.П.";
        for(int i=0;i<3;i++){
            LocalDate day=NOW.plusWeeks(i);
            String url=base(day);
            site.pages.put(url+"cp.htm",catalog(NAME).replace("</table>",
                "<tr><td><a href='"+other+"'>"+name+"</a></td></tr></table>"));
            site.pages.put(url+other,teacher(day,name));
        }
        check(Repository.refresh(site.ctx).retryAt==0,"second teacher missing");
        CountDownLatch blocked=new CountDownLatch(3),release=new CountDownLatch(1);
        CountDownLatch preview=new CountDownLatch(1),done=new CountDownLatch(2);
        AtomicReference<Exception> problem=new AtomicReference<>();
        CachedNetwork.server=url->{
            if(url.endsWith(ID)){
                // Some platform network reads do not respond to interruption.
                boolean stopped=false;
                blocked.countDown();
                while(release.getCount()!=0)try{release.await();}
                catch(InterruptedException e){stopped=true;}
                if(stopped){Thread.currentThread().interrupt();throw new InterruptedIOException();}
            }
            return site.serve(url);
        };
        LatestTeacherLoad loads=new LatestTeacherLoad();
        try{
            loads.submit(()->{
                try{TeacherRepository.refreshOne(site.ctx,ID,false);}
                catch(InterruptedIOException ignored){}
                catch(IOException e){problem.set(e);}
                finally{done.countDown();}
            });
            check(blocked.await(3,TimeUnit.SECONDS),"three old requests never started");
            loads.submit(()->{
                try{TeacherRepository.refreshOne(site.ctx,other,false,NOW,false,state->{
                    if(Teachers.week(state.schedules.get(other),NOW)!=null)preview.countDown();
                });}
                catch(IOException e){problem.set(e);}
                finally{done.countDown();}
            });
            check(preview.await(3,TimeUnit.SECONDS),"cancelled downloads occupied all workers for the new selection");
        }finally{
            release.countDown();
            try{check(done.await(5,TimeUnit.SECONDS),"request did not finish");}
            finally{loads.close();}
        }
        check(problem.get()==null,"load failed "+problem.get());
        Teachers.State state=TeacherRepository.read(site.ctx);
        check(!state.errors.containsKey(ID) && !state.schedules.containsKey(ID),"cancelled selection was published");
        check(state.schedules.get(other).weeks.size()==3,"new selection incomplete");
    }

    static void switchGroup()throws Exception{
        SyncRecoveryTest site=site(1);
        String other="2Б1";
        site.pages.put(site.current+"cg.htm",site.pages.get(site.current+"cg.htm")+"<a href='cg2.htm'>"+other+"</a>");
        site.pages.put(site.current+"cg2.htm",group(NOW,"Биология").replace(GROUP,other));
        check(Repository.refresh(site.ctx).retryAt==0,"missing group links");
        site.calls.clear();
        CountDownLatch blocked=new CountDownLatch(1),release=new CountDownLatch(1),finished=new CountDownLatch(1);
        CachedNetwork.server=url->{
            if(url.equals(Timetable.SOURCE)){
                boolean stopped=false;
                blocked.countDown();
                try{
                    while(release.getCount()!=0)try{release.await();}
                    catch(InterruptedException e){stopped=true;}
                    if(stopped){Thread.currentThread().interrupt();throw new InterruptedIOException();}
                }finally{finished.countDown();}
            }
            return site.serve(url);
        };
        FutureTask<Repository.Snapshot> original=new FutureTask<>(()->Repository.refresh(site.ctx));
        Thread caller=new Thread(original);
        ExecutorService callers=Executors.newSingleThreadExecutor();
        caller.start();
        try{
            check(blocked.await(3,TimeUnit.SECONDS),"original request missing");
            original.cancel(true);caller.join(3000);
            check(!caller.isAlive(),"cancelled group subscriber still waiting");
            Future<Repository.Snapshot> next=callers.submit(()->Repository.automatic(site.ctx,other,NOW,null,null));
            Repository.Snapshot result;
            try{result=next.get(3,TimeUnit.SECONDS);}
            catch(TimeoutException e){throw new AssertionError("cancelled source blocks a new group with valid cached links",e);}
            check(result.weeks.size()==1 && result.retryAt==0,"second group not ready");
            check(site.calls.size()==1 && site.calls.contains(site.current+"cg2.htm"),"unexpected requests "+site.calls);
        }finally{
            release.countDown();callers.shutdownNow();
            check(finished.await(3,TimeUnit.SECONDS),"leaked original request");
        }
    }

    static void cataloguePipeline()throws Exception{
        SyncRecoveryTest site=new SyncRecoveryTest();
        LocalDate next=NOW.plusWeeks(1);
        site.addWeek(next);
        CountDownLatch blocked=new CountDownLatch(1),release=new CountDownLatch(1),early=new CountDownLatch(1);
        CachedNetwork.server=url->{
            if(url.equals(base(next)+"cg.htm")){blocked.countDown();waitOn(release);}
            if(url.equals(site.current+"cp.htm"))early.countDown();
            return site.serve(url);
        };
        ExecutorService callers=Executors.newSingleThreadExecutor();
        try{
            Future<Repository.Snapshot> job=callers.submit(()->Repository.refresh(site.ctx));
            check(blocked.await(3,TimeUnit.SECONDS),"slow index missing");
            check(early.await(3,TimeUnit.SECONDS),"known catalogue page waited for an unrelated index");
            check(TeacherRepository.read(site.ctx).entries.get(ID).urls.size()==1,"published an incomplete catalogue");
            release.countDown();
            check(job.get(5,TimeUnit.SECONDS).retryAt==0,"failed refresh");
            check(TeacherRepository.read(site.ctx).entries.get(ID).urls.size()==2,"missing new date");
            check(site.calls.size()==8 && new HashSet<>(site.calls).size()==8,"unexpected requests "+site.calls);
        }finally{release.countDown();callers.shutdownNow();}
    }

    static void sharedPage()throws Exception{
        SyncRecoveryTest site=new SyncRecoveryTest();
        LocalDate next=NOW.plusWeeks(1);
        site.addWeek(next);
        String url=site.current+"cp.htm";
        site.pages.put(base(next)+"cg.htm",site.pages.get(base(next)+"cg.htm").replace("cp.htm",url));
        CountDownLatch checked=new CountDownLatch(1);
        CachedNetwork.server=request->{
            if(request.equals(base(next)+"cg.htm"))waitOn(checked);
            if(request.equals(url)){
                site.calls.add(request);checked.countDown();
                return new ConditionalHttpCache.Response(304,null);
            }
            return site.serve(request);
        };
        CachedNetwork.catalogueParses.set(0);CachedNetwork.catalogueReads.set(0);
        check(Repository.refresh(site.ctx).retryAt==0,"shared address failed");
        Teachers.Entry saved=TeacherRepository.read(site.ctx).entries.get(ID);
        check(saved.urls.size()==2 && (site.current+ID).equals(saved.urls.get(next)),"late shared date lost");
        check(Collections.frequency(site.calls,url)==1 && CachedNetwork.catalogueParses.get()==0
            && CachedNetwork.catalogueReads.get()==0,"repeated shared catalogue work");
    }

    static void incompleteIndex()throws Exception{
        SyncRecoveryTest site=new SyncRecoveryTest();
        LocalDate next=NOW.plusWeeks(1);
        site.addWeek(next);
        CountDownLatch started=new CountDownLatch(1),cancelled=new CountDownLatch(1);
        CountDownLatch release=new CountDownLatch(1);
        CachedNetwork.server=url->{
            if(url.equals(site.current+"cp.htm")){
                started.countDown();
                try{waitOn(release);}
                catch(InterruptedIOException stopped){cancelled.countDown();throw stopped;}
            }
            if(url.equals(base(next)+"cg.htm")){
                waitOn(started);throw new IOException("missing index");
            }
            return site.serve(url);
        };
        Teachers.State original=TeacherRepository.read(site.ctx);
        try{
            Repository.Snapshot partial=Repository.refresh(site.ctx);
            check(partial.retryCatalogue && partial.retryWeeks.contains(next),"missing retry flags");
            check(cancelled.await(3,TimeUnit.SECONDS),"pending catalogue work not cancelled");
            check(TeacherRepository.read(site.ctx).entries==original.entries,"published a partial catalogue");
        }finally{release.countDown();}
        CachedNetwork.server=site::serve;
        check(Repository.automatic(site.ctx,GROUP,NOW,null,null).retryAt==0,"incomplete index not retried");
        check(TeacherRepository.read(site.ctx).entries.get(ID).urls.size()==2,"incomplete catalogue after recovery");
    }

    static void bulk(int count,int weeks)throws Exception{
        SyncRecoveryTest site=site(weeks);
        ScheduleStore store=ScheduleStore.get(site.ctx);
        Teachers.State seed=ScheduleStore.edit(store.teacher(null));
        seed.entries=new LinkedHashMap<>();
        for(int i=1;i<=count;i++){
            Teachers.Entry entry=new Teachers.Entry();entry.id="cp"+i+".htm";entry.name="Учитель "+i;
            for(int w=0;w<weeks;w++){
                LocalDate day=NOW.plusWeeks(w);
                String url=base(day)+entry.id;
                entry.urls.put(day,url);site.pages.put(url,teacher(day,entry.name));
            }
            seed.entries.put(entry.id,entry);
        }
        store.saveCatalogue(seed);
        for(String id:seed.entries.keySet())store.saveTeacher(id,null,null);
        int concurrent=count==2?4:3;
        CountDownLatch blocked=new CountDownLatch(concurrent),release=new CountDownLatch(1);
        CachedNetwork.server=url->{blocked.countDown();waitOn(release);return site.serve(url);};
        FutureTask<TeacherRepository.RefreshResult> work=new FutureTask<>(()->TeacherRepository.refreshVisited(site.ctx));
        Thread coordinator=new Thread(work);
        coordinator.start();
        try{
            check(blocked.await(5,TimeUnit.SECONDS),"insufficient concurrency in a small batch");
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(coordinator.getState()!=Thread.State.WAITING && System.nanoTime()<until)Thread.sleep(1);
            int queued=((ThreadPoolExecutor)Workers.teachers).getQueue().size();
            check(queued<=3,"too many teacher tasks waiting for the same three workers: "+queued);
        }finally{release.countDown();coordinator.join(10000);}
        TeacherRepository.RefreshResult result=work.get(5,TimeUnit.SECONDS);
        check(result.failed==0 && result.changed==count,"lost results during batch refill");
        check(site.calls.size()==count*weeks && new HashSet<>(site.calls).size()==count*weeks,"duplicate batch requests");
        check(TeacherRepository.read(site.ctx).schedules.size()==count,"missing teacher data");
    }

    static void manyWeeks()throws Exception{
        SyncRecoveryTest site=site(12);
        CountDownLatch blocked=new CountDownLatch(3),release=new CountDownLatch(1);
        CachedNetwork.server=url->{blocked.countDown();waitOn(release);return site.serve(url);};
        ExecutorService callers=Executors.newSingleThreadExecutor();
        try{
            Future<Teachers.State> work=callers.submit(()->TeacherRepository.refreshOne(site.ctx,ID,true));
            check(blocked.await(5,TimeUnit.SECONDS),"three weeks did not overlap");
            int queued=((ThreadPoolExecutor)Workers.teacherWeeks).getQueue().size();
            check(queued<=2,"prefetch queued every remaining week: "+queued);
            release.countDown();
            Teachers.Schedule loaded=work.get(10,TimeUnit.SECONDS).schedules.get(ID);
            check(loaded.weeks.size()==12 && site.calls.size()==12 && new HashSet<>(site.calls).size()==12,
                "weeks missing or duplicated");
        }finally{release.countDown();callers.shutdownNow();}
    }

    static void switchBusyGroup()throws Exception{
        SyncRecoveryTest site=site(3);
        String other="2Б1";
        for(int i=0;i<3;i++){
            LocalDate day=NOW.plusWeeks(i);
            String base=base(day);
            site.pages.put(base+"cg.htm",site.pages.get(base+"cg.htm")+"<a href='cg2.htm'>"+other+"</a>");
            site.pages.put(base+"cg2.htm",group(day,"Биология").replace(GROUP,other));
        }
        check(Repository.refresh(site.ctx).retryAt==0,"missing group links");
        site.calls.clear();
        CountDownLatch blocked=new CountDownLatch(3),release=new CountDownLatch(1),finished=new CountDownLatch(3);
        CachedNetwork.server=url->{
            if(url.endsWith("cg1.htm")){
                blocked.countDown();
                try{
                    // A read already inside the platform socket may outlive its subscriber.
                    while(release.getCount()!=0)try{release.await();}
                    catch(InterruptedException ignored){}
                    throw new InterruptedIOException();
                }finally{finished.countDown();}
            }
            return site.serve(url);
        };
        FutureTask<Repository.Snapshot> original=new FutureTask<>(()->Repository.automatic(site.ctx,GROUP,NOW,null,null));
        Thread caller=new Thread(original);
        ExecutorService callers=Executors.newSingleThreadExecutor();
        caller.start();
        try{
            check(blocked.await(3,TimeUnit.SECONDS),"three old weeks did not start");
            original.cancel(true);caller.join(3000);
            check(!caller.isAlive(),"old subscriber still waiting");
            Future<Repository.Snapshot> next=callers.submit(()->Repository.automatic(site.ctx,other,NOW,null,null));
            Repository.Snapshot result;
            try{result=next.get(3,TimeUnit.SECONDS);}
            catch(TimeoutException e){throw new AssertionError("all group workers occupied by abandoned downloads",e);}
            check(result.weeks.size()==3 && result.retryAt==0,"new group incomplete");
            check(site.calls.size()==3 && new HashSet<>(site.calls).size()==3,"unexpected work "+site.calls);
            check(Repository.read(site.ctx,GROUP).retryAt==0,"cancellation caused backoff");
        }finally{
            original.cancel(true);release.countDown();callers.shutdownNow();
            check(finished.await(3,TimeUnit.SECONDS),"old group workers still running");
        }
    }

    static void manyGroups()throws Exception{
        SyncRecoveryTest site=new SyncRecoveryTest();
        for(int i=1;i<18;i++)site.addWeek(NOW.plusWeeks(i));
        CountDownLatch blocked=new CountDownLatch(3),release=new CountDownLatch(1),catalogue=new CountDownLatch(1);
        CachedNetwork.server=url->{
            if(url.endsWith("cg1.htm")){blocked.countDown();waitOn(release);}
            return site.serve(url);
        };
        ExecutorService callers=Executors.newSingleThreadExecutor();
        try{
            Future<Repository.Snapshot> work=callers.submit(()->Repository.refresh(site.ctx,NOW,null,state->{
                if(state.entries.get(ID).urls.size()==18)catalogue.countDown();
            }));
            check(blocked.await(3,TimeUnit.SECONDS),"week requests did not overlap");
            check(catalogue.await(5,TimeUnit.SECONDS),"catalogue blocked by old weeks");
            int queued=((ThreadPoolExecutor)Workers.weeks).getQueue().size();
            check(queued<=3,"prefetched every remaining group week: "+queued);
            release.countDown();
            Repository.Snapshot loaded=work.get(10,TimeUnit.SECONDS);
            check(loaded.retryAt==0 && loaded.weeks.size()==18,"group weeks missing");
            check(site.calls.size()==56 && new HashSet<>(site.calls).size()==56,"missing or duplicate URLs "+site.calls);
        }finally{release.countDown();callers.shutdownNow();}
    }

    static void catalogueQueue()throws Exception{
        SyncRecoveryTest site=new SyncRecoveryTest();
        for(int i=1;i<18;i++)site.addWeek(NOW.plusWeeks(i));
        CountDownLatch blocked=new CountDownLatch(3),release=new CountDownLatch(1);
        CountDownLatch weeks=new CountDownLatch(1);
        CachedNetwork.server=url->{
            if(url.endsWith("cp.htm")){blocked.countDown();waitOn(release);}
            return site.serve(url);
        };
        ExecutorService callers=Executors.newSingleThreadExecutor();
        try{
            Future<Repository.Snapshot> work=callers.submit(()->Repository.refresh(site.ctx,NOW,
                state->{if(state.weeks.size()==18)weeks.countDown();},null));
            check(blocked.await(5,TimeUnit.SECONDS),"three catalogue loads did not overlap");
            check(weeks.await(5,TimeUnit.SECONDS),"catalogue blocked group weeks");
            int queued=((ThreadPoolExecutor)Workers.teachers).getQueue().size();
            check(queued<=3,"catalogue queued every remaining page: "+queued);
            release.countDown();
            Repository.Snapshot loaded=work.get(10,TimeUnit.SECONDS);
            check(loaded.retryAt==0 && loaded.weeks.size()==18 && TeacherRepository.read(site.ctx).entries.get(ID).urls.size()==18,
                "catalogue or group weeks missing");
            check(site.calls.size()==56 && new HashSet<>(site.calls).size()==56,"missing or duplicate URLs "+site.calls);
        }finally{release.countDown();callers.shutdownNow();}
    }

    static void cancelIndexes()throws Exception{
        SyncRecoveryTest site=new SyncRecoveryTest();
        for(int i=1;i<18;i++)site.addWeek(NOW.plusWeeks(i));
        CountDownLatch blocked=new CountDownLatch(6),release=new CountDownLatch(1);
        AtomicInteger starts=new AtomicInteger();
        CachedNetwork.server=url->{
            if(url.endsWith("cg.htm")){
                starts.incrementAndGet();
                blocked.countDown();
                while(release.getCount()!=0)try{release.await();}
                catch(InterruptedException ignored){}
                throw new InterruptedIOException();
            }
            return site.serve(url);
        };
        FutureTask<Repository.Snapshot> original=new FutureTask<>(()->Repository.refresh(site.ctx));
        Thread caller=new Thread(original);
        caller.start();
        try{
            check(blocked.await(5,TimeUnit.SECONDS),"parallel index checks did not start");
            original.cancel(true);caller.join(3000);
            Workers.refresh.submit(()->{}).get(5,TimeUnit.SECONDS);
            release.countDown();
            // Drain the index readers before checking for abandoned requests.
            CountDownLatch idle=new CountDownLatch(3);
            List<Future<?>> drained=new ArrayList<>();
            for(int i=0;i<3;i++)drained.add(Workers.teachers.submit(()->{idle.countDown();waitOn(idle);return null;}));
            for(Future<?> job:drained)job.get(5,TimeUnit.SECONDS);
            check(starts.get()==6,"abandoned index requests started after cancellation: "+starts.get());
            check(Repository.read(site.ctx).retryAt==0,"cancelled group wrongly put into backoff");
        }finally{original.cancel(true);release.countDown();}
    }

    static void cancelWait(boolean teacher)throws Exception{
        SyncRecoveryTest site=site(1);
        CountDownLatch blocked=new CountDownLatch(1),release=new CountDownLatch(1);
        AtomicInteger requests=new AtomicInteger();
        CachedNetwork.server=url->{
            requests.incrementAndGet();
            blocked.countDown();waitOn(release);return site.serve(url);
        };
        Callable<Object> request=()->teacher ? TeacherRepository.refreshOne(site.ctx,ID,true)
            : CachedNetwork.fetch(site.ctx,site.current+ID,3000000);
        FutureTask<Object> first=new FutureTask<>(request);
        FutureTask<Boolean> second=new FutureTask<>(()->{
            try{request.call();return false;}
            catch(InterruptedIOException stopped){return Thread.currentThread().isInterrupted();}
        });
        Thread waiter=new Thread(second);
        new Thread(first).start();
        try{
            check(blocked.await(3,TimeUnit.SECONDS),"first request not started");
            waiter.start();
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while(waiter.getState()!=Thread.State.BLOCKED && waiter.getState()!=Thread.State.WAITING
                    && System.nanoTime()<until)Thread.sleep(1);
            waiter.interrupt();
            try{check(second.get(2,TimeUnit.SECONDS),"interrupt lost");}
            catch(TimeoutException e){throw new AssertionError("cancelled waiter still blocked behind network request",e);}
            check(requests.get()==1 && !first.isDone(),"cancelling one user affected another");
        }finally{release.countDown();first.get(5,TimeUnit.SECONDS);waiter.join(5000);}
    }

    public static void main(String[] args)throws Exception{
        if(args.length==0)args=new String[]{"open","cancelIndexes","catalogQueue","busy","groupQueue","visited","long","two","bulk","switchGroup","pipeline","shared","incomplete","switchTeacher","indexes","teacherCancel","urlCancel"};
        for(String scenario:args){
            switch(scenario){
                case "busy":switchBusyGroup();break;
                case "groupQueue":manyGroups();break;
                case "catalogQueue":catalogueQueue();break;
                case "cancelIndexes":cancelIndexes();break;
                case "open":weeks(false);break;
                case "visited":weeks(true);break;
                case "switchTeacher":switchTeacher();break;
                case "switchGroup":switchGroup();break;
                case "pipeline":cataloguePipeline();break;
                case "shared":sharedPage();break;
                case "incomplete":incompleteIndex();break;
                case "two":bulk(2,2);break;
                case "bulk":bulk(80,1);break;
                case "long":manyWeeks();break;
                case "indexes":indexes();break;
                case "teacherCancel":cancelWait(true);break;
                case "urlCancel":cancelWait(false);break;
                default:throw new AssertionError(scenario);
            }
            System.out.println("PASS: "+scenario);
        }
    }
}
