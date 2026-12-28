package ru.mkeiit.schedule;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.*;
import java.util.*;

/** One reusable table for the group and teacher screens. */
@android.annotation.SuppressLint("ViewConstructor") // Created only in Java with required model arguments.
final class LessonTable extends LinearLayout {
    private final AppColors colors;
    private final boolean teacher;
    private final TextView message;
    private final LinearLayout headings,body;
    private final List<Row> rows=new ArrayList<>();
    private int visibleRows,extraHeight;

    LessonTable(MainActivity activity,AppColors palette,boolean forTeacher){
        super(activity);
        colors=palette;teacher=forTeacher;
        setOrientation(VERTICAL);
        message=label("",16,false);addView(message,new LayoutParams(-1,0,1));
        headings=new LinearLayout(activity);
        headings.addView(label("№",11,true),new LayoutParams(dp(28),-1));
        if(teacher)headings.addView(label("Группа · предмет · кабинет",11,false),new LayoutParams(0,-1,1));
        else for(int i=1;i<=2;i++)headings.addView(label("Подгруппа "+i,11,true),new LayoutParams(0,-1,1));
        addView(headings,new LayoutParams(-1,dp(22)));
        body=new LinearLayout(activity);body.setOrientation(VERTICAL);
        addView(body,new LayoutParams(-1,0,1));
    }
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    int minimumTableHeight(){
        if(visibleRows==0)return dp(72);
        float scale=Math.max(1f,getResources().getConfiguration().fontScale);
        return dp(22)+visibleRows*dp(Math.round(29*scale)+4)+extraHeight;
    }
    private static int extraLines(String text){
        if(text==null)return 0;
        int lines=1;
        for(int i=text.indexOf('\n');i>=0;i=text.indexOf('\n',i+1))lines++;
        return Math.max(0,lines-2);
    }
    private TextView label(String value,int size,boolean bold){
        TextView t=new TextView(getContext());
        t.setGravity(Gravity.CENTER);t.setText(value);t.setTextSize(size);t.setTextColor(colors.muted);
        if(bold)t.setTypeface(null,Typeface.BOLD);
        return t;
    }
    private TextView cell(){
        TextView t=label("",14,false);t.setPadding(dp(5),dp(2),dp(5),dp(2));
        if(!teacher){t.setMaxLines(4);t.setEllipsize(TextUtils.TruncateAt.END);}
        t.setAutoSizeTextTypeUniformWithConfiguration(teacher?8:9,14,1,TypedValue.COMPLEX_UNIT_SP);
        return t;
    }
    private final class Row {
        final LinearLayout line=new LinearLayout(getContext());
        final TextView number=label("",15,true),left=cell();
        TextView right;
        Row(){
            GradientDrawable bg=new GradientDrawable();bg.setColor(colors.surface);bg.setCornerRadius(dp(10));
            line.setBackground(bg);
            number.setTextColor(colors.accent);
            line.addView(number,new LayoutParams(dp(28),-1));line.addView(left,new LayoutParams(0,-1,1));
            LayoutParams params=new LayoutParams(-1,0,1);params.setMargins(0,dp(2),0,dp(2));body.addView(line,params);
        }
        void bind(int index,String first,String second){
            line.setVisibility(VISIBLE);
            // All rows share the available height. A parallel lesson may need
            // additional lines for a second group and classroom in just this row.
            int extra=Math.max(extraLines(first),extraLines(second));
            int height=extra==0?0:extra*dp(Math.round(12*Math.max(1f,getResources().getConfiguration().fontScale)));
            LayoutParams params=(LayoutParams)line.getLayoutParams();
            if(params.height!=height){params.height=height;line.setLayoutParams(params);}
            extraHeight+=height;
            String n=String.valueOf(index);
            if(!n.contentEquals(number.getText()))number.setText(n);
            if(second!=null && right==null){right=cell();line.addView(right,new LayoutParams(0,-1,1));}
            if(right!=null)right.setVisibility(second==null?GONE:VISIBLE);
            fill(left,first,second!=null);
            if(second!=null)fill(right,second,true);
        }
        void fill(TextView view,String value,boolean split){
            boolean empty=value.isEmpty();
            String text=empty?"—":value;
            if(!text.contentEquals(view.getText()))view.setText(text);
            view.setTextColor(empty?colors.muted:colors.text);
            view.setGravity(split && !empty?Gravity.CENTER_VERTICAL:Gravity.CENTER);
        }
    }
    void empty(String text,boolean dayOff){
        visibleRows=0;
        headings.setVisibility(GONE);body.setVisibility(GONE);
        message.setVisibility(VISIBLE);message.setText(text);
        message.setGravity(dayOff?Gravity.CENTER:Gravity.CENTER_VERTICAL);
        message.setTextSize(dayOff?20:16);message.setTextColor(dayOff?colors.text:colors.muted);
    }
    private void prepare(int count,boolean showGroups){
        visibleRows=count;extraHeight=0;
        message.setVisibility(GONE);headings.setVisibility(VISIBLE);body.setVisibility(VISIBLE);
        for(int i=1;i<headings.getChildCount();i++)headings.getChildAt(i).setVisibility(showGroups?VISIBLE:GONE);
        while(rows.size()<count)rows.add(new Row());
        for(int i=count;i<rows.size();i++)rows.get(i).line.setVisibility(GONE);
    }
    void group(List<Timetable.Lesson> lessons,int subgroup){
        int last=6;
        for(Timetable.Lesson l:lessons)last=Math.max(last,l.number);
        prepare(last,subgroup==0);
        for(int i=1;i<=last;i++){
            boolean split=subgroup==0;
            for(Timetable.Lesson l:lessons)if(l.number==i && l.subgroup==0)split=false;
            StringBuilder left=new StringBuilder(),right=new StringBuilder();
            for(Timetable.Lesson l:lessons)if(l.number==i){
                StringBuilder value=split && l.subgroup==2?right:left;
                if(value.length()>0)value.append("\n");
                value.append(l.subject);
                if(!l.room.isEmpty())value.append(" · ").append(l.room);
                if(!l.teacher.isEmpty())value.append("\n").append(l.teacher);
            }
            rows.get(i-1).bind(i,left.toString(),split?right.toString():null);
        }
    }
    void teacher(List<Teachers.Lesson> lessons){
        int first=1,last=6;
        for(Teachers.Lesson l:lessons){first=Math.min(first,l.number);last=Math.max(last,l.number);}
        prepare(last-first+1,true);
        for(int i=first;i<=last;i++){
            StringBuilder value=new StringBuilder();
            for(Teachers.Lesson l:lessons)if(l.number==i){
                if(value.length()>0)value.append("\n");
                if(!l.group.isEmpty())value.append(l.group).append(" · ");
                value.append(l.subject);
                if(!l.room.isEmpty())value.append("\nКабинет ").append(l.room);
            }
            rows.get(i-first).bind(i,value.toString(),null);
        }
    }
}
