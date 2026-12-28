package ru.mkeiit.schedule;

import android.app.job.*;
import android.content.*;
import java.util.concurrent.*;

public class DailyJob extends JobService {
    private static final ExecutorService executor=Workers.pool(1);
    private Future<?> running;
    static Future<?> schedule(Context context) {
        Context app=context.getApplicationContext();
        // JobScheduler calls can wait for system_server. They are independent of
        // the first frame and of loading the offline timetable.
        return executor.submit(()->{
            JobScheduler scheduler=(JobScheduler)app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if(scheduler!=null && scheduler.getPendingJob(302)==null)
                scheduler.schedule(new JobInfo.Builder(302,new ComponentName(app,DailyJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
                    .setPeriodic(Repository.DAY,2*60*60*1000L).build());
        });
    }
    @Override public boolean onStartJob(JobParameters params) {
        running=executor.submit(()->{
            boolean retry=false;
            try {
                String group=GroupSettings.selected(this);
                Repository.Snapshot cached=Repository.read(this,group);
                // The two-hour JobScheduler window can start a little before the 24h mark.
                boolean inWindow=cached.retryAt==0 && System.currentTimeMillis()-cached.checked>=Repository.DAY-2*60*60*1000L;
                if(cached.due() || inWindow){
                    Repository.Snapshot result=RefreshCoordinator.run(getApplicationContext(),group,null,null,null,!inWindow);
                    GroupSettings.saveCatalog(this,result);
                    retry=result.retryAt>0;
                }
            }
            catch(Exception e) { retry=true; }
            if(!Thread.currentThread().isInterrupted()) jobFinished(params,retry);
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) {
        if(running!=null) running.cancel(true);
        return true;
    }
}
