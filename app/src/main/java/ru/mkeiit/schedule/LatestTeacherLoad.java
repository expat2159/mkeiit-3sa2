package ru.mkeiit.schedule;

import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;

/** Keeps only the latest pending selection. Called from the main thread. */
final class LatestTeacherLoad {
    // Two workers let the new selection start if a cancelled network call is still winding down.
    private final ThreadPoolExecutor workers=Workers.pool(2);
    private FutureTask<Void> current;

    void submit(Runnable load){
        cancel();
        current=new FutureTask<>(load,null);
        workers.execute(current);
    }

    void cancel(){
        if(current==null)return;
        current.cancel(true);
        workers.remove(current);
        current=null;
    }

    void close(){
        cancel();
        workers.shutdownNow();
    }
}
