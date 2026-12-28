package ru.mkeiit.schedule;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/** Fits the original image; pinch around the fingers, then drag within its bounds. */
@android.annotation.SuppressLint("ViewConstructor") // Created only in Java with required model arguments.
public final class ZoomImageView extends View {
    private final Bitmap bitmap;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private float fit=1,zoom=1,x,y;
    private boolean multiple,tapped;
    private final ScaleGestureDetector scale;
    private final GestureDetector gestures;
    private final BellBitmap source;
    private final ExecutorService io;
    private Bitmap detail;
    private RectF position;
    private volatile int generation;
    private Future<?> pending;
    private Rect detailedArea;
    private final Runnable sharpen=this::requestDetail;
    ZoomImageView(Context context,BellBitmap source,ExecutorService io){
        super(context);this.source=source;this.io=io;this.bitmap=source.bitmap;setFocusable(true);
        scale=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector detector){
                float next=Math.max(1,Math.min(6,zoom*detector.getScaleFactor()));
                float ratio=next/zoom;
                x=detector.getFocusX()-(detector.getFocusX()-x)*ratio;
                y=detector.getFocusY()-(detector.getFocusY()-y)*ratio;
                zoom=next;constrain();moved();return true;
            }
        });
        gestures=new GestureDetector(context,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent event){return true;}
            @Override public boolean onScroll(MotionEvent first,MotionEvent last,float dx,float dy){
                if(!scale.isInProgress() && zoom>1){x-=dx;y-=dy;constrain();moved();}return true;
            }
            @Override public boolean onSingleTapUp(MotionEvent event){tapped=!multiple && zoom==1;return true;}
        });
        // A tap remains a tap; two quick taps must not initiate one-finger zoom.
        scale.setQuickScaleEnabled(false);
    }
    private void cancelDetail(){
        generation++;
        removeCallbacks(sharpen);
        if(pending!=null){pending.cancel(false);pending=null;}
    }
    private void moved(){
        cancelDetail();
        if(zoom>1 && source.sampleSize>1)postDelayed(sharpen,120);
        else{detail=null;detailedArea=null;}
        invalidate();
    }
    private void requestDetail(){
        if(!isAttachedToWindow() || io.isShutdown() || fit<=0)return;
        int ticket=generation;
        float sx=source.width/(bitmap.getWidth()*fit*zoom),sy=source.height/(bitmap.getHeight()*fit*zoom);
        Rect area=new Rect(Math.max(0,(int)(-x*sx)),Math.max(0,(int)(-y*sy)),
            Math.min(source.width,(int)Math.ceil((getWidth()-x)*sx)),Math.min(source.height,(int)Math.ceil((getHeight()-y)*sy)));
        if(area.isEmpty() || area.equals(detailedArea))return;
        pending=io.submit(()->{
            if(generation!=ticket)return;
            Bitmap tile=source.detail(area);
            if(tile!=null && generation==ticket)post(()->{
                if(generation!=ticket || !isAttachedToWindow())return;
                float dx=(float)bitmap.getWidth()/source.width,dy=(float)bitmap.getHeight()/source.height;
                position=new RectF(area.left*dx,area.top*dy,area.right*dx,area.bottom*dy);
                detailedArea=area;detail=tile;invalidate();
            });
        });
    }
    @Override protected void onDetachedFromWindow(){
        cancelDetail();detail=null;detailedArea=null;super.onDetachedFromWindow();
    }
    @Override public boolean performClick(){super.performClick();return true;}
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){
        if(bitmap==null || w<=0 || h<=0)return;
        float next=Math.min((float)w/bitmap.getWidth(),(float)h/bitmap.getHeight());
        if(oldw>0 && oldh>0 && fit>0 && zoom>1){
            // Anchor the same point in the original at the centre of the viewport.
            x=w*.5f-(oldw*.5f-x)*next/fit;
            y=h*.5f-(oldh*.5f-y)*next/fit;
            fit=next;constrain();
        }else{
            fit=next;zoom=1;
            x=(w-bitmap.getWidth()*fit)/2;y=(h-bitmap.getHeight()*fit)/2;
        }
        moved();
    }
    private void constrain(){
        if(bitmap==null)return;
        float w=bitmap.getWidth()*fit*zoom,h=bitmap.getHeight()*fit*zoom;
        x=w<=getWidth()?(getWidth()-w)/2:Math.max(getWidth()-w,Math.min(0,x));
        y=h<=getHeight()?(getHeight()-h)/2:Math.max(getHeight()-h,Math.min(0,y));
    }
    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);if(bitmap==null)return;
        int save=canvas.save();canvas.translate(x,y);canvas.scale(fit*zoom,fit*zoom);canvas.drawBitmap(bitmap,0,0,paint);
        if(detail!=null)canvas.drawBitmap(detail,null,position,paint);
        canvas.restoreToCount(save);
    }
    @Override public boolean onTouchEvent(MotionEvent event){
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN)multiple=false;
        if(event.getPointerCount()>1)multiple=true;
        tapped=false;scale.onTouchEvent(event);gestures.onTouchEvent(event);
        if(tapped)performClick();
        if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent((zoom>1 || multiple)
            && event.getActionMasked()!=MotionEvent.ACTION_UP && event.getActionMasked()!=MotionEvent.ACTION_CANCEL);
        return true;
    }
}
