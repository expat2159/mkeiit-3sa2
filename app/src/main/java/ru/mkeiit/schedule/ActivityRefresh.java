package ru.mkeiit.schedule;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.time.LocalDate;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** One screen's subscription survives configuration changes. Only the main
 * thread touches the current activity and any undelivered completion. */
final class ActivityRefresh {
    final String group;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Future<?> job;
    private MainActivity screen;
    private Consumer<MainActivity> completion;
    private boolean cancelled;

    ActivityRefresh(MainActivity activity,ExecutorService executor,String group,LocalDate day,
                    String teacher,LocalDate teacherDay,boolean automatic){
        this.group=group;
        screen=activity;
        Context app=activity.getApplicationContext();
        job=executor.submit(()->refresh(app,day,teacher,teacherDay,automatic));
    }
    void detach(){screen=null;}
    void attach(MainActivity activity){
        screen=activity;
        deliver();
    }
    void cancel(){
        cancelled=true;screen=null;completion=null;
        job.cancel(true);
    }
    private void progress(Consumer<MainActivity> event){
        main.post(()->{if(screen!=null)event.accept(screen);});
    }
    private void deliver(){
        if(screen==null || completion==null)return;
        MainActivity target=screen;
        Consumer<MainActivity> result=completion;
        screen=null;completion=null;
        result.accept(target);
    }
    private void refresh(Context app,LocalDate day,String teacher,LocalDate teacherDay,boolean automatic){
        Repository.Snapshot fresh=null;
        String problem="";
        try{
            fresh=RefreshCoordinator.run(app,group,day,
                partial->progress(activity->activity.groupProgress(partial)),
                teachers->progress(activity->activity.teacherProgress(teachers)),automatic,
                teacher==null?null:new TeacherRepository.Selection(teacher,teacherDay));
            if(teacher!=null && !TeacherRepository.read(app).visited.contains(teacher))
                TeacherRepository.refreshOne(app,teacher,true,teacherDay,false);
        }catch(Exception e){
            if(Thread.currentThread().isInterrupted())return;
            problem="Не удалось обновить. Сохранённые данные доступны.";
        }
        Repository.Snapshot result=fresh;
        String message=problem;
        Teachers.State teachers=TeacherRepository.read(app);
        main.post(()->{
            if(cancelled)return;
            completion=activity->activity.refreshFinished(result,teachers,message);
            deliver();
        });
    }
}
