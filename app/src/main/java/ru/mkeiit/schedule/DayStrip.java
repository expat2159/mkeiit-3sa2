package ru.mkeiit.schedule;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.Function;

/** A moving ribbon of consecutive days. Only this view owns date dragging. */
@android.annotation.SuppressLint("ViewConstructor") // Created only in Java with required model arguments.
public final class DayStrip extends View {
    public interface Listener {void selected(LocalDate date,LocalDate first);}
    enum DayState {UNKNOWN,EMPTY,LESSONS}
    private LocalDate first,selected;
    private long selectedOffset;
    private final String[] weekdays=new String[25],labels=new String[25];
    private final boolean[] available=new boolean[25];
    private final Function<LocalDate,DayState> status;
    private final AppColors colors;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density,textSize;
    private final int slop;
    private float downX,downY,offset;
    private boolean dragging,blocked;
    private Listener listener;
    private static final DateTimeFormatter DESCRIPTION=DateTimeFormatter.ofPattern("d MMMM yyyy",new Locale("ru"));
    private static final String[] WEEKDAYS=new String[7];
    private static final String[] NUMBERS=new String[32],MARKED=new String[32];
    static{
        DateTimeFormatter formatter=DateTimeFormatter.ofPattern("EE",new Locale("ru"));
        for(java.time.DayOfWeek day:java.time.DayOfWeek.values())WEEKDAYS[day.ordinal()]=formatter.format(day);
        for(int i=1;i<=31;i++){NUMBERS[i]=String.valueOf(i);MARKED[i]=i+" •";}
    }
    DayStrip(Context context,Function<LocalDate,DayState> status){
        super(context);colors=AppAppearance.colors(context);this.status=status;
        density=getResources().getDisplayMetrics().density;textSize=12*getResources().getDisplayMetrics().scaledDensity;
        slop=ViewConfiguration.get(context).getScaledTouchSlop();setFocusable(true);setClickable(true);
    }
    void bind(LocalDate first,LocalDate selected,boolean scrollOnly){
        boolean newSelection=!selected.equals(this.selected);
        int from=0,to=labels.length;
        if(scrollOnly && this.first!=null){
            long delta=first.toEpochDay()-this.first.toEpochDay();
            if(Math.abs(delta)<labels.length){
                int source=Math.max(0,(int)delta),target=Math.max(0,(int)-delta);
                int count=labels.length-Math.abs((int)delta);
                System.arraycopy(weekdays,source,weekdays,target,count);
                System.arraycopy(labels,source,labels,target,count);
                System.arraycopy(available,source,available,target,count);
                if(delta>=0)from=count;else to=target;
            }
        }
        this.first=first;this.selected=selected;offset=0;
        selectedOffset=selected.toEpochDay()-first.toEpochDay();
        for(int i=from;i<to;i++){
            LocalDate date=first.plusDays(i-8);
            DayState state=status.apply(date);
            weekdays[i]=WEEKDAYS[date.getDayOfWeek().ordinal()];available[i]=state!=DayState.UNKNOWN;
            labels[i]=(state==DayState.LESSONS?MARKED:NUMBERS)[date.getDayOfMonth()];
        }
        invalidate();
        if(newSelection)setContentDescription("Полоса дней. Выбрано "+selected.format(DESCRIPTION)+". Двигайте пальцем влево или вправо, либо нажмите день.");
    }
    public void setListener(Listener listener){this.listener=listener;}
    boolean displays(LocalDate date){
        long offset=date.toEpochDay()-first.toEpochDay();
        return offset>=-8 && offset<labels.length-8;
    }
    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);float width=getWidth()/7f;if(width<=0)return;
        int start=Math.max(-8,Math.min(7,(int)Math.floor(-offset/width)-1));

        for(int i=start;i<=start+9;i++){
            float left=i*width+offset;boolean active=i==selectedOffset;
            paint.setColor(active?colors.accent:colors.surface);
            canvas.drawRoundRect(left+density,0,left+width-density,getHeight(),9*density,9*density,paint);
            paint.setColor(active?colors.onAccent:available[i+8]?colors.text:colors.muted);
            paint.setTypeface(active?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);paint.setTextSize(textSize);paint.setTextAlign(Paint.Align.CENTER);
            float center=left+width/2f;
            canvas.drawText(weekdays[i+8],center,getHeight()*.38f,paint);
            canvas.drawText(labels[i+8],center,getHeight()*.78f,paint);
        }
    }
    @Override public boolean onTouchEvent(MotionEvent event){
        float x=event.getX(),y=event.getY();
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                downX=x;downY=y;offset=0;dragging=false;blocked=false;return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                blocked=true;offset=0;invalidate();return true;
            case MotionEvent.ACTION_MOVE:
                if(blocked)return true;
                float dx=x-downX,dy=y-downY;
                if(!dragging && Math.abs(dy)>slop && Math.abs(dy)>=Math.abs(dx)){blocked=true;return true;}
                if(!dragging && Math.abs(dx)>slop && Math.abs(dx)>Math.abs(dy)*1.5f){dragging=true;getParent().requestDisallowInterceptTouchEvent(true);}
                if(dragging){offset=dx;invalidate();}return true;
            case MotionEvent.ACTION_UP:
                getParent().requestDisallowInterceptTouchEvent(false);
                if(!blocked && listener!=null){
                    final LocalDate target,begin;
                    if(dragging){int shift=DayStripPosition.shift(offset,getWidth()/7f);target=selected;begin=first.plusDays(shift);offset=-shift*(getWidth()/7f);invalidate();}
                    else{performClick();target=DayStripPosition.tapped(first,x,getWidth()/7f);begin=first;}
                    post(()->listener.selected(target,begin));
                }else{offset=0;invalidate();}
                dragging=false;return true;
            case MotionEvent.ACTION_CANCEL:
                dragging=false;blocked=true;offset=0;invalidate();getParent().requestDisallowInterceptTouchEvent(false);return true;
        }
        return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}
    @Override public boolean onKeyDown(int keyCode,KeyEvent event){
        if(listener!=null && (keyCode==KeyEvent.KEYCODE_DPAD_LEFT || keyCode==KeyEvent.KEYCODE_DPAD_RIGHT)){
            int shift=keyCode==KeyEvent.KEYCODE_DPAD_RIGHT?1:-1;
            listener.selected(selected,first.plusDays(shift));return true;
        }
        return super.onKeyDown(keyCode,event);
    }
}
