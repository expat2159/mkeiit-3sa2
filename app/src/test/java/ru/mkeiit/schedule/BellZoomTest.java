package ru.mkeiit.schedule;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.view.View;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk={31,35})
public class BellZoomTest {
    private static final class Pending extends AbstractExecutorService {
        final ArrayDeque<Runnable> jobs=new ArrayDeque<>();
        public void execute(Runnable job){jobs.add(job);}
        public boolean isShutdown(){return false;}
        public boolean isTerminated(){return false;}
        public boolean awaitTermination(long time,TimeUnit unit){return true;}
        public void shutdown(){}
        public List<Runnable> shutdownNow(){return Collections.emptyList();}
    }
    @Test public void cancelObsoleteDetailOnMovementAndDetach()throws Exception{
        ActivityController<Activity> ctl=Robolectric.buildActivity(Activity.class).setup();
        Activity screen=ctl.get();
        File original=new File(screen.getCacheDir(),"detail.png");
        try{
            Bitmap data=Bitmap.createBitmap(2400,1600,Bitmap.Config.RGB_565);
            try(FileOutputStream output=new FileOutputStream(original)){
                assertTrue(data.compress(Bitmap.CompressFormat.PNG,100,output));
            }
            data.recycle();
            byte[] encoded=java.nio.file.Files.readAllBytes(original.toPath());
            BellBitmap.validate(encoded);
            assertThrows(java.io.IOException.class,()->BellBitmap.validate(
                java.util.Arrays.copyOf(encoded,encoded.length*3/4)));
            BellBitmap source=BellBitmap.load(original,320*640);
            assertNotNull(source);
            assertEquals(1200,source.bitmap.getWidth());
            assertNull(source.detail(new Rect(0,0,2400,1600)));
            Pending pending=new Pending();
            ZoomImageView view=new ZoomImageView(screen,source,pending);
            screen.setContentView(view);
            view.layout(0,0,320,480);
            Field zoom=ZoomImageView.class.getDeclaredField("zoom");zoom.setAccessible(true);
            Method moved=ZoomImageView.class.getDeclaredMethod("moved");moved.setAccessible(true);
            Method request=ZoomImageView.class.getDeclaredMethod("requestDetail");request.setAccessible(true);
            zoom.setFloat(view,4);moved.invoke(view);request.invoke(view);
            assertEquals(1,pending.jobs.size());
            Runnable old=pending.jobs.remove();
            zoom.setFloat(view,5);moved.invoke(view);
            assertTrue("Obsolete detail is still queued",old instanceof Future && ((Future<?>)old).isCancelled());
            request.invoke(view);
            assertEquals(1,pending.jobs.size());
            Runnable current=pending.jobs.remove();
            screen.setContentView(new View(screen));
            assertTrue("Detached image still queues work",current instanceof Future && ((Future<?>)current).isCancelled());
        }finally{ctl.pause().stop().destroy();original.delete();}
    }
}
