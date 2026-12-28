package ru.mkeiit.schedule;

import android.view.*;
import java.util.*;
import java.lang.reflect.Field;
import java.time.LocalDate;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk={31,35},qualifiers="w320dp-h640dp-mdpi")
public class WeekNavigationTest {
    private static Object field(MainActivity a, String name) throws Exception {
        Field f=MainActivity.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(a);
    }
    private static void collect(View root, Set<View> views) {
        views.add(root);
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++) collect(group.getChildAt(i),views);
        }
    }
    private static Set<View> views(MainActivity a) throws Exception {
        Set<View> set=Collections.newSetFromMap(new IdentityHashMap<>());
        collect((View)field(a,"root"),set);
        return set;
    }
    private static void measure(View root,int width,int height){
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                     View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        root.layout(0,0,width,height);
    }
    private static void set(MainActivity a,String name,Object value)throws Exception{
        Field f=MainActivity.class.getDeclaredField(name);f.setAccessible(true);f.set(a,value);
    }
    private static void checkReachable(MainActivity a,String last)throws Exception{
        android.widget.ScrollView root=(android.widget.ScrollView)field(a,"root");
        for(int h:new int[]{320,360,640}){
            root.scrollTo(0,0);
            measure(root,h==640?320:640,h);
            View cell=GroupUiTest.find(root,last);
            assertNotNull(cell);
            assertTrue("unreadable lesson at height "+h,cell.getHeight()>=28);
            android.widget.TextView label=(android.widget.TextView)cell;
            assertTrue("last lesson text clipped at "+h+" (content "+label.getLayout().getHeight()+
                    ", available "+(label.getHeight()-label.getPaddingTop()-label.getPaddingBottom())+")",
                label.getLayout().getHeight()<=label.getHeight()-label.getPaddingTop()-label.getPaddingBottom());
            assertEquals(h<640,root.canScrollVertically(1));
            root.scrollTo(0,10000);
            android.graphics.Rect r=new android.graphics.Rect(0,0,cell.getWidth(),cell.getHeight());
            root.offsetDescendantRectToMyCoords(cell,r);
            assertTrue("last lesson not reachable at "+h,r.bottom-root.getScrollY()<=root.getHeight());
        }
    }
    private static <T extends View> T find(MainActivity activity,Class<T> type)throws Exception{
        for(View view:views(activity))if(type.isInstance(view))return type.cast(view);
        throw new AssertionError("Missing "+type.getSimpleName());
    }
    @Test public void catalogueUpdatePreservesSearchAndVisibleTeacher()throws Exception{
        ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
        try{
            MainActivity a=ctl.get();View root=(View)field(a,"root");
            java.lang.reflect.Method render=MainActivity.class.getDeclaredMethod("render");render.setAccessible(true);
            Teachers.State first=new Teachers.State();
            for(int i=1;i<=70;i++){
                Teachers.Entry entry=new Teachers.Entry();entry.id="cp"+i+".htm";entry.name="Иванов "+i;
                first.entries.put(entry.id,entry);
            }
            set(a,"teacherData",first);set(a,"selectedTab",1);render.invoke(a);measure(root,320,640);
            android.widget.EditText query=find(a,android.widget.EditText.class);
            android.widget.ListView list=find(a,android.widget.ListView.class);
            android.widget.ListAdapter adapter=list.getAdapter();
            assertTrue(query.requestFocus());query.setText("иван");query.setSelection(2);
            list.setSelectionFromTop(15,-7);measure(root,320,640);
            int position=list.getFirstVisiblePosition(),top=list.getChildAt(0).getTop();
            assertTrue(position>0);
            Teachers.State second=new Teachers.State();
            Teachers.Entry added=new Teachers.Entry();added.id="cp0.htm";added.name="Иванова А.А.";
            second.entries.put(added.id,added);
            second.entries.putAll(first.entries);
            Teachers.Entry unrelated=new Teachers.Entry();unrelated.id="cp71.htm";unrelated.name="Петров П.П.";
            second.entries.put(unrelated.id,unrelated);
            set(a,"teacherData",second);render.invoke(a);measure(root,320,640);
            assertSame(query,find(a,android.widget.EditText.class));
            assertTrue(query.hasFocus());assertEquals(2,query.getSelectionStart());
            assertSame(list,find(a,android.widget.ListView.class));assertSame(adapter,list.getAdapter());
            assertEquals(71,adapter.getCount());
            assertEquals(position+1,list.getFirstVisiblePosition());
            assertEquals(top,list.getChildAt(0).getTop());
            query.setText("пет");assertEquals(1,adapter.getCount());assertSame(unrelated,adapter.getItem(0));
            query.setText("ххх");assertEquals(0,adapter.getCount());
            set(a,"teacherData",new Teachers.State());set(a,"busy",true);render.invoke(a);
            android.widget.TextView empty=(android.widget.TextView)list.getEmptyView();
            assertTrue(empty.getText().toString().contains("Загружаем"));
            set(a,"busy",false);render.invoke(a);
            assertTrue(empty.getText().toString().contains("Обновить"));
        }finally{ctl.stop().destroy();}
    }
    @Test public void unchangedBellsRetainZoomWhenWarningAppears()throws Exception{
        ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
        try{
            MainActivity a=ctl.get();View root=(View)field(a,"root");
            java.lang.reflect.Method render=MainActivity.class.getDeclaredMethod("render");render.setAccessible(true);
            java.io.File file=new java.io.File(a.getCacheDir(),"zoom.png");
            android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(100,160,android.graphics.Bitmap.Config.ARGB_8888);
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(file)){
                assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out));
            }
            Bells.Image original=new Bells.Image();original.fingerprint="abc";original.checked=System.currentTimeMillis();
            original.title="Звонки";
            set(a,"bitmapSource",original);set(a,"bellsBitmap",BellBitmap.load(file,1000000));
            Repository.Snapshot data=new Repository.Snapshot();data.bells=original;
            set(a,"data",data);set(a,"selectedTab",2);render.invoke(a);measure(root,320,640);
            ZoomImageView panel=find(a,ZoomImageView.class);
            Field zoom=ZoomImageView.class.getDeclaredField("zoom");zoom.setAccessible(true);zoom.setFloat(panel,2.5f);
            data.bellsError="Офлайн";render.invoke(a);measure(root,320,640);
            assertSame(panel,find(a,ZoomImageView.class));assertEquals(2.5f,zoom.getFloat(panel),0.01f);
            assertTrue(views(a).stream().anyMatch(v->v instanceof android.widget.TextView && v.getVisibility()==View.VISIBLE
                && ((android.widget.TextView)v).getText().toString().contains("сохранённый оригинал")));
            data.bells=null;render.invoke(a);
            assertFalse(views(a).contains(panel));
        }finally{ctl.stop().destroy();}
    }
    @Test public void statusOnlyChangesWhenTextChanges()throws Exception{
        ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
        try{
            MainActivity a=ctl.get();android.widget.TextView status=(android.widget.TextView)field(a,"status");
            java.lang.reflect.Method render=MainActivity.class.getDeclaredMethod("render");render.setAccessible(true);
            List<String> writes=new ArrayList<>();
            status.addTextChangedListener(new android.text.TextWatcher(){
                public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                public void onTextChanged(CharSequence s,int start,int before,int count){writes.add(s.toString());}
                public void afterTextChanged(android.text.Editable editable){}
            });
            for(int i=0;i<5;i++)render.invoke(a);
            assertTrue(writes.toString(),writes.isEmpty());
            set(a,"error","Нет сети");render.invoke(a);render.invoke(a);
            assertEquals(Collections.singletonList("Нет сети"),writes);
            set(a,"error","");render.invoke(a);assertEquals(2,writes.size());
            set(a,"resumed",true);
            java.lang.reflect.Method notice=MainActivity.class.getDeclaredMethod("showSyncNotice",String.class);
            notice.setAccessible(true);
            notice.invoke(a,"Обновлено");notice.invoke(a,"Проверено");
            assertEquals(Arrays.asList("Обновлено","Проверено"),writes.subList(2,writes.size()));
        }finally{ctl.stop().destroy();}
    }
    @Test public void compactSchedules()throws Exception{
        ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
        try{
            MainActivity a=ctl.get();LocalDate day=(LocalDate)field(a,"selectedDay");
            Timetable.Week group=new Timetable.Week();
            group.days.put(day,Collections.singletonList(new Timetable.Lesson(6,0,"Алгебра","101","")));
            Repository.Snapshot s=new Repository.Snapshot();s.weeks.add(group);
            java.lang.reflect.Method apply=MainActivity.class.getDeclaredMethod("applyGroupSnapshot",Repository.Snapshot.class);
            apply.setAccessible(true);apply.invoke(a,s);
            java.lang.reflect.Method render=MainActivity.class.getDeclaredMethod("render");render.setAccessible(true);render.invoke(a);
            checkReachable(a,"Алгебра · 101");
            Teachers.Week week=new Teachers.Week();week.name="Иванов";
            week.days.put(day,Collections.singletonList(new Teachers.Lesson(6,"3СА2","Физика","204")));
            Teachers.Schedule schedule=new Teachers.Schedule();schedule.weeks.add(week);
            Teachers.State teachers=new Teachers.State();teachers.schedules.put("cp1.htm",schedule);
            set(a,"teacherData",teachers);set(a,"selectedTeacherId","cp1.htm");set(a,"selectedTab",1);
            render.invoke(a);
            checkReachable(a,"3СА2 · Физика\nКабинет 204");
            LessonTable table=(LessonTable)field(a,"table");
            int normal=table.minimumTableHeight();
            week.days.put(day,Arrays.asList(new Teachers.Lesson(6,"3СА2","Физика","204"),
                new Teachers.Lesson(6,"3СА1","Алгебра","205")));
            render.invoke(a);
            checkReachable(a,"3СА2 · Физика\nКабинет 204\n3СА1 · Алгебра\nКабинет 205");
            assertTrue(table.minimumTableHeight()>normal);
            android.widget.ScrollView root=(android.widget.ScrollView)field(a,"root");
            root.setPadding(12,8+24,12,4); // 640 dp display with a 24 dp system status bar
            measure(root,320,640);
            assertFalse("a single status line should leave room for both classes",root.canScrollVertically(1));
            root.setPadding(12,8,12,4);
            week.days.put(day.plusDays(1),Collections.singletonList(new Teachers.Lesson(6,"3СА1","Химия","212")));
            set(a,"teacherDay",day.plusDays(1));
            render.invoke(a);
            checkReachable(a,"3СА1 · Химия\nКабинет 212");
            assertEquals(normal,table.minimumTableHeight());
        }finally{ctl.stop().destroy();}
    }
    private static void checkLandscape(MainActivity a,String last,String navigation)throws Exception{
        android.widget.ScrollView root=(android.widget.ScrollView)field(a,"root");
        root.setPadding(12,32,12,4);
        measure(root,640,320);
        assertFalse("all six lessons should fit next to the controls",root.canScrollVertically(1));
        View controls=GroupUiTest.find(root,navigation);
        android.widget.TextView cell=(android.widget.TextView)GroupUiTest.find(root,last);
        assertNotNull(controls);assertNotNull(cell);
        android.graphics.Rect r=new android.graphics.Rect(),button=new android.graphics.Rect();
        cell.getDrawingRect(r);root.offsetDescendantRectToMyCoords(cell,r);
        controls.getDrawingRect(button);root.offsetDescendantRectToMyCoords(controls,button);
        assertTrue(button.right<=r.left && r.right<=640-root.getPaddingRight());
        assertTrue(r.bottom<=320-root.getPaddingBottom() && r.top>=root.getPaddingTop());
        assertTrue(cell.getLayout().getHeight()<=cell.getHeight()-cell.getPaddingTop()-cell.getPaddingBottom());
        controls.performClick();
        assertSame(cell,GroupUiTest.find(root,last));
    }
    @Test @Config(qualifiers="w640dp-h320dp-land-mdpi")
    public void landscapeSchedulesFitWithSystemBar()throws Exception{
        ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
        try{
            MainActivity a=ctl.get();LocalDate day=(LocalDate)field(a,"selectedDay");
            Timetable.Week group=new Timetable.Week();
            group.days.put(day,Collections.singletonList(new Timetable.Lesson(6,0,"Алгебра","101","")));
            Repository.Snapshot s=new Repository.Snapshot();s.weeks.add(group);
            java.lang.reflect.Method apply=MainActivity.class.getDeclaredMethod("applyGroupSnapshot",Repository.Snapshot.class);
            apply.setAccessible(true);apply.invoke(a,s);
            java.lang.reflect.Method render=MainActivity.class.getDeclaredMethod("render");render.setAccessible(true);render.invoke(a);
            checkLandscape(a,"Алгебра · 101","Следующая неделя");
            Teachers.Week week=new Teachers.Week();week.name="Иванов";
            week.days.put(day,Arrays.asList(new Teachers.Lesson(6,"3СА2","Физика","204"),
                new Teachers.Lesson(6,"3СА1","Алгебра","205")));
            Teachers.Schedule schedule=new Teachers.Schedule();schedule.weeks.add(week);
            Teachers.State teachers=new Teachers.State();teachers.schedules.put("cp1.htm",schedule);
            set(a,"teacherData",teachers);set(a,"selectedTeacherId","cp1.htm");set(a,"selectedTab",1);
            render.invoke(a);
            checkLandscape(a,"3СА2 · Физика\nКабинет 204\n3СА1 · Алгебра\nКабинет 205","Следующая неделя преподавателя");
            View root=(View)field(a,"root");
            GroupUiTest.find(root,"Звонки").performClick();
            assertNull(GroupUiTest.find(root,"Следующая неделя преподавателя"));
            GroupUiTest.find(root,"Расписание").performClick();
            checkLandscape(a,"Алгебра · 101","Предыдущая неделя");
        }finally{ctl.stop().destroy();}
    }
    @Test public void onlyChangedWeeksIndexed()throws Exception{
        ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
        try{
            MainActivity a=ctl.get();LocalDate day=(LocalDate)field(a,"selectedDay");
            java.lang.reflect.Method apply=MainActivity.class.getDeclaredMethod("applyGroupSnapshot",Repository.Snapshot.class);
            apply.setAccessible(true);
            int[] scans={0};
            Timetable.Week group=new Timetable.Week();
            group.days=new TreeMap<LocalDate,List<Timetable.Lesson>>(){
                @Override public Set<LocalDate> keySet(){scans[0]++;return super.keySet();}
            };
            group.days.put(day,Collections.emptyList());
            Repository.Snapshot s=new Repository.Snapshot();s.weeks.add(group);
            assertEquals(true,apply.invoke(a,s));
            Repository.Snapshot status=Repository.copy(s);status.checked=1;
            assertEquals(false,apply.invoke(a,status));
            Repository.Snapshot future=Repository.copy(s);
            Timetable.Week other=new Timetable.Week();other.days.put(day.plusWeeks(8),Collections.emptyList());
            future.weeks.add(other);
            assertEquals(false,apply.invoke(a,future));
            assertEquals(1,scans[0]);
            assertEquals(true,apply.invoke(a,new Repository.Snapshot()));
            assertTrue(((Map<?,?>)field(a,"days")).isEmpty());
        }finally{ctl.stop().destroy();}
    }
    @Test public void ribbonOnlyReadsEnteringDays()throws Exception{
        ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
        try{
            MainActivity a=ctl.get();LocalDate first=(LocalDate)field(a,"stripStart");
            List<LocalDate> reads=new ArrayList<>();
            Timetable.Week week=new Timetable.Week();
            week.days=new TreeMap<LocalDate,List<Timetable.Lesson>>(){
                @Override public List<Timetable.Lesson> get(Object key){reads.add((LocalDate)key);return super.get(key);}
            };
            for(int i=-16;i<32;i++)week.days.put(first.plusDays(i),Collections.emptyList());
            Repository.Snapshot snapshot=new Repository.Snapshot();snapshot.weeks.add(week);
            java.lang.reflect.Method apply=MainActivity.class.getDeclaredMethod("applyGroupSnapshot",Repository.Snapshot.class);
            apply.setAccessible(true);apply.invoke(a,snapshot);
            java.lang.reflect.Method render=MainActivity.class.getDeclaredMethod("render");render.setAccessible(true);render.invoke(a);
            reads.clear();
            View root=(View)field(a,"root");
            GroupUiTest.find(root,"Следующая неделя").performClick();
            assertEquals(7,reads.size());
            assertEquals(first.plusDays(17),reads.get(0));
            reads.clear();
            GroupUiTest.find(root,"Предыдущая неделя").performClick();
            assertEquals(7,reads.size());
            assertEquals(first.minusDays(8),reads.get(0));
            reads.clear();
            render.invoke(a);
            assertTrue("explicit render must refresh the visible data",reads.contains(first));
        }finally{ctl.stop().destroy();}
    }
    @Test public void partialRibbonMatchesFullBindingAcrossYearBoundary()throws Exception{
        java.util.function.Function<LocalDate,DayStrip.DayState> status=day->
            DayStrip.DayState.values()[day.getDayOfMonth()%3];
        DayStrip moving=new DayStrip(RuntimeEnvironment.getApplication(),status);
        DayStrip reference=new DayStrip(RuntimeEnvironment.getApplication(),status);
        LocalDate selected=LocalDate.of(2026,12,30),first=selected.minusDays(2);
        for(int shift:new int[]{0,1,-1,7,-7,8,-9,24,-24,25,-25,93,-730}){
            first=first.plusDays(shift);
            moving.bind(first,selected,true);reference.bind(first,selected,false);
            for(String name:new String[]{"weekdays","labels","available","selectedOffset"}){
                Field field=DayStrip.class.getDeclaredField(name);field.setAccessible(true);
                assertTrue(name+" after "+shift,Objects.deepEquals(field.get(reference),field.get(moving)));
            }
        }
    }
    @Test public void offlineResumeAndMondayMidnightPruneGroupHistory()throws Exception{
        ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
        MainActivity a=ctl.get();
        try{
            Shadows.shadowOf(a.getSystemService(android.net.ConnectivityManager.class)).clearAllNetworks();
            java.time.ZoneId zone=java.time.ZoneId.of("Europe/Moscow");
            LocalDate monday=LocalDate.of(2026,10,19);
            java.time.Instant boundary=monday.plusWeeks(1).atStartOfDay(zone).toInstant();
            set(a,"calendarClock",java.time.Clock.fixed(boundary.minusMillis(500),zone));
            Repository.Snapshot snapshot=new Repository.Snapshot();
            for(int offset:new int[]{-9,-8,0}){
                Timetable.Week week=new Timetable.Week();week.url="w"+offset;
                week.days.put(monday.plusWeeks(offset),new ArrayList<>());
                snapshot.weeks.add(week);
            }
            ScheduleStore store=ScheduleStore.get(a);
            String group=GroupSettings.selected(a);
            store.saveGroup(group,snapshot,true);
            ctl.resume();
            java.util.concurrent.ExecutorService io=(java.util.concurrent.ExecutorService)field(a,"teacherIo");
            io.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            Workers.refresh.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(2,store.group(group).weeks.size());
            set(a,"calendarClock",java.time.Clock.fixed(boundary,zone));
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(501));
            Workers.refresh.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(Collections.singletonList("w0"),store.rows.keys("group/"+group));
        }finally{ctl.pause().stop().destroy();}
    }
    @Test public void midnightChangesOnlyTheLabelAndStopsWhenPaused()throws Exception{
        ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
        MainActivity a=ctl.get();
        try{
            Shadows.shadowOf(a.getSystemService(android.net.ConnectivityManager.class)).clearAllNetworks();
            java.time.ZoneId zone=java.time.ZoneId.of("Europe/Moscow");
            LocalDate last=LocalDate.of(2026,12,31);
            java.time.Instant boundary=last.plusDays(1).atStartOfDay(zone).toInstant();
            set(a,"calendarClock",java.time.Clock.fixed(boundary.minusMillis(500),zone));
            set(a,"selectedDay",last);
            java.lang.reflect.Method render=MainActivity.class.getDeclaredMethod("render");
            render.setAccessible(true);render.invoke(a);
            ctl.resume();
            android.widget.TextView label=(android.widget.TextView)field(a,"dateLabel");
            View strip=(View)field(a,"ribbon");
            assertTrue(label.getText().toString().startsWith("Сегодня"));
            set(a,"calendarClock",java.time.Clock.fixed(boundary,zone));
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(501));
            assertEquals(last,field(a,"selectedDay"));
            assertEquals(last.plusDays(1),field(a,"labelToday"));
            assertSame(strip,field(a,"ribbon"));
            assertFalse(label.getText().toString().startsWith("Сегодня"));
            android.os.Handler handler=(android.os.Handler)field(a,"calendarHandler");
            Runnable midnight=(Runnable)field(a,"midnight");
            assertTrue(handler.hasCallbacks(midnight));
            ctl.pause();
            assertFalse(handler.hasCallbacks(midnight));
        }finally{ctl.stop().destroy();}
    }
    @Test public void switchWeek() throws Exception {
        ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
        try {
            MainActivity a=ctl.get();
            LocalDate day=(LocalDate)field(a,"selectedDay");
            Timetable.Week week=new Timetable.Week();
            List<Timetable.Lesson> lessons=new ArrayList<>();
            for(int i=1;i<=6;i++) lessons.add(new Timetable.Lesson(i,0,"Предмет "+i,"123","Преподаватель"));
            week.days.put(day,lessons);
            Repository.Snapshot snapshot=new Repository.Snapshot();
            snapshot.weeks.add(week);
            java.lang.reflect.Method apply=MainActivity.class.getDeclaredMethod("applyGroupSnapshot",Repository.Snapshot.class);
            apply.setAccessible(true);apply.invoke(a,snapshot);
            java.lang.reflect.Method render=MainActivity.class.getDeclaredMethod("render");render.setAccessible(true);render.invoke(a);
            for(int i=1;i<=6;i++)org.junit.Assert.assertNotNull(GroupUiTest.find((View)field(a,"root"),"Предмет "+i+" · 123\nПреподаватель"));
            Set<View> before=views(a);
            LocalDate first=(LocalDate)field(a,"stripStart");
            GroupUiTest.find((View)field(a,"root"),"Следующая неделя").performClick();
            assertEquals(day,field(a,"selectedDay"));
            assertEquals(first.plusWeeks(1),field(a,"stripStart"));
            Set<View> after=views(a);
            int total=after.size();
            after.removeAll(before);
            assertEquals(0,after.size());
            System.out.printf("views before=%d, after=%d, new=%d%n",before.size(),total,after.size());
        } finally {ctl.stop().destroy();}
    }
}
