package ru.mkeiit.schedule;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

final class Workers {
    private static final AtomicInteger ids=new AtomicInteger();
    static final int GROUP_WORKERS=3, TEACHER_WORKERS=3, TEACHER_WEEK_WORKERS=2;
    static final ExecutorService refresh=pool(1), bells=pool(1), visits=pool(1), teachers=pool(TEACHER_WORKERS);
    // Each refresh submits at most GROUP_WORKERS weeks. A new group can use
    // the spare thread while cancelled reads are returning from the socket.
    static final ExecutorService weeks=pool(GROUP_WORKERS+1);
    // A teacher worker may be waiting for these results. Never queue its
    // individual weeks behind other waiting teachers.
    static final ExecutorService teacherWeeks=pool(TEACHER_WEEK_WORKERS);
    static final Semaphore network=new Semaphore(4,true);
    static ThreadPoolExecutor pool(int n){
        ThreadPoolExecutor executor=new ThreadPoolExecutor(n,n,30,TimeUnit.SECONDS,new LinkedBlockingQueue<>(),r->{
            Thread t=new Thread(r,"schedule-"+ids.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }
}
