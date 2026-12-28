package ru.mkeiit.schedule;

import android.content.Context;
import java.io.*;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=31)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class StorageTest {
    private Context context;
    @Before public void setup(){
        ScheduleStore.close();
        context=RuntimeEnvironment.getApplication();
        context.deleteDatabase("offline.db");
    }
    @After public void close(){ScheduleStore.close();}
    @Test public void migrate134AndRestart()throws Exception{
        for(String file:new String[]{"schedule.bin","teachers.bin"}){
            try(InputStream input=getClass().getResourceAsStream("/legacy/"+file)){
                Files.copy(input,new File(context.getFilesDir(),file).toPath());
            }
        }
        LocalDate day=LocalDate.of(2026,10,19);
        for(int pass=0;pass<2;pass++){
            Repository.Snapshot s=Repository.read(context);
            assertEquals(999,s.checked);
            assertEquals("Math",s.weeks.get(0).days.get(day).get(0).subject);
            assertNull(s.bells.bytes);
            Bells.Image shared=Repository.read(context,"2П1,4").bells;
            assertEquals(s.bells.fingerprint,shared.fingerprint);
            assertArrayEquals(new byte[]{42,15,12},Files.readAllBytes(ScheduleStore.get(context).image(shared.fingerprint).toPath()));
            Teachers.State teachers=TeacherRepository.read(context,"cp1.htm");
            assertEquals("Teacher",teachers.entries.get("cp1.htm").name);
            Teachers.Schedule schedule=teachers.schedules.get("cp1.htm");
            assertEquals(888,schedule.checked);
            assertEquals("Math",Teachers.week(schedule,day).days.get(day).get(0).subject);
            assertFalse(new File(context.getFilesDir(),"teachers.bin").exists());
            assertFalse(new File(context.getFilesDir(),"schedule.bin").exists());
            ScheduleStore.close();
        }
    }
    @Test @Config(sdk={31,35}) public void mixedWriteRollsBackAndCanBeRetried(){
        Rows db=ScheduleStore.get(context).rows;
        ScheduleStore.Batch seed=new ScheduleStore.Batch();
        seed.raw("first","a",new byte[]{1});seed.raw("first","b",new byte[]{2});
        seed.raw("second","a",new byte[]{3});seed.raw("second","b",new byte[]{4});
        db.write(seed.data);
        ScheduleStore.Batch changes=new ScheduleStore.Batch();
        changes.raw("first","a",null);changes.raw("first","b",new byte[]{5,6});
        changes.raw("second","a",new byte[]{7});changes.raw("second","b",null);
        changes.raw("second","c",new byte[]{8,9,10});
        db.getWritableDatabase().execSQL("CREATE TRIGGER reject_row BEFORE INSERT ON records WHEN NEW.item='c' "
            +"BEGIN SELECT RAISE(ABORT, 'test write failure'); END");
        assertThrows(android.database.SQLException.class,()->db.write(changes.data));
        assertArrayEquals(new byte[]{1},db.read("first").get("a"));
        assertArrayEquals(new byte[]{2},db.read("first").get("b"));
        assertArrayEquals(new byte[]{3},db.read("second").get("a"));
        assertArrayEquals(new byte[]{4},db.read("second").get("b"));
        db.getWritableDatabase().execSQL("DROP TRIGGER reject_row");
        db.write(changes.data);
        ScheduleStore.close();
        Rows cold=ScheduleStore.get(context).rows;
        assertEquals(Collections.singletonList("b"),cold.keys("first"));
        assertArrayEquals(new byte[]{5,6},cold.read("first").get("b"));
        assertArrayEquals(new byte[]{7},cold.read("second").get("a"));
        assertNull(cold.read("second").get("b"));
        assertArrayEquals(new byte[]{8,9,10},cold.read("second").get("c"));
    }
    private void seedWeeks(String group,LocalDate monday,int... offsets)throws IOException{
        Repository.Snapshot snapshot=new Repository.Snapshot();
        for(int offset:offsets){
            Timetable.Week week=new Timetable.Week();week.url=group+offset;
            week.days.put(monday.plusWeeks(offset),new ArrayList<>());
            snapshot.weeks.add(week);
        }
        ScheduleStore.get(context).saveGroup(group,snapshot,true);
    }
    @Test @Config(sdk={31,35}) public void cleanupKeepsLatestAndFuture()throws Exception{
        LocalDate monday=LocalDate.of(2026,10,19);
        ScheduleStore store=ScheduleStore.get(context);
        seedWeeks("current",monday,-12,-9,-8,-7,-6,-5,-4,-3,-2,-1,0,1,25);
        seedWeeks("inactive",monday,-12,-10);
        seedWeeks("single",monday,-30);
        assertTrue(store.pruneHistory(monday.plusDays(6)));
        assertEquals(11,store.group("current").weeks.size());
        assertTrue(store.rows.keys("group/current").containsAll(java.util.Arrays.asList("current-8","current0","current1","current25")));
        assertEquals("inactive-10",store.group("inactive").weeks.get(0).url);
        assertEquals(1,store.group("single").weeks.size());
        ScheduleStore.close();
        store=ScheduleStore.get(context);
        seedWeeks("later",monday,-15,0);
        assertFalse(store.pruneHistory(monday.plusDays(6)));
        assertEquals(2,store.group("later").weeks.size());
        assertTrue(store.pruneHistory(monday.plusWeeks(1)));
        assertEquals(1,store.group("later").weeks.size());
        assertFalse(store.rows.keys("group/current").contains("current-8"));
        assertTrue(store.rows.keys("group/current").contains("current-7"));
    }
    @Test public void failedCleanupRollsBackAndCanRetry()throws Exception{
        LocalDate monday=LocalDate.of(2026,10,19);
        ScheduleStore store=ScheduleStore.get(context);
        seedWeeks("current",monday,-10,0);
        android.database.sqlite.SQLiteDatabase db=store.rows.getWritableDatabase();
        db.execSQL("CREATE TRIGGER reject_marker BEFORE INSERT ON records WHEN NEW.owner='maintenance' "
            +"BEGIN SELECT RAISE(ABORT, 'test write failure'); END");
        assertThrows(IOException.class,()->store.pruneHistory(monday));
        assertEquals(2,store.rows.keys("group/current").size());
        db.execSQL("DROP TRIGGER reject_marker");
        assertTrue(store.pruneHistory(monday));
        assertEquals(1,store.group("current").weeks.size());
    }
    @Test public void evictedGroupCannotResurrectAnOldWeekAfterAnAddressChange()throws Exception{
        ScheduleStore store=ScheduleStore.get(context);
        String name=Timetable.DEFAULT_GROUP;
        LocalDate day=LocalDate.of(2026,10,19);
        Repository.Snapshot initial=new Repository.Snapshot();
        Timetable.Week old=new Timetable.Week();old.url="first";
        old.days.put(day,Collections.emptyList());initial.weeks.add(old);
        store.saveGroup(name,initial,true);
        Repository.Snapshot update=store.group(name);
        // A slow refresh may finish after the user opened other groups.
        for(int i=1;i<=5;i++)store.group("another"+i);
        Timetable.Week moved=new Timetable.Week();moved.url="second";moved.days=old.days;
        update.weeks.set(0,moved);
        store.saveGroup(name,update,true);
        ScheduleStore.close();
        Repository.Snapshot cold=Repository.read(context,name);
        assertEquals(1,cold.weeks.size());
        assertEquals("second",cold.weeks.get(0).url);
    }
    @Test @Config(sdk={31,35}) public void openTeacherFlushesCompletedWeeksAndCancellationDropsOnlyPendingOnes()throws Exception{
        ScheduleStore store=ScheduleStore.get(context);
        Teachers.Entry entry=new Teachers.Entry();entry.id="cp5.htm";entry.name="Иванов И.И.";
        Teachers.State catalog=ScheduleStore.edit(store.teacher(null));
        catalog.entries=new java.util.LinkedHashMap<>();catalog.entries.put(entry.id,entry);
        store.saveCatalogue(catalog);
        store.saveTeacher(entry.id,null,null);
        Teachers.State initial=store.teacher(null);
        Teachers.Schedule saved=new Teachers.Schedule();saved.checked=11;
        Teachers.Week week=new Teachers.Week();week.url="valid";week.name=entry.name;
        week.days.put(LocalDate.of(2026,12,21),new ArrayList<>());saved.weeks.add(week);
        ScheduleStore.PendingChecks pending=store.new PendingChecks();
        synchronized(store){pending.add(new ScheduleStore.Check(entry,null,saved));}
        assertSame(saved,store.teacher(entry.id).schedules.get(entry.id));
        assertTrue(initial.schedules.isEmpty());
        Teachers.Schedule cancelled=new Teachers.Schedule();cancelled.checked=22;
        cancelled.weeks.add(week);
        synchronized(store){pending.add(new ScheduleStore.Check(entry,saved,cancelled));}
        pending.close();
        pending.flush();
        synchronized(store){
            assertThrows(InterruptedIOException.class,()->pending.add(new ScheduleStore.Check(entry,saved,cancelled)));
        }
        assertSame(saved,store.teacher(entry.id).schedules.get(entry.id));
        ScheduleStore.close();
        Teachers.Schedule cold=ScheduleStore.get(context).teacher(entry.id).schedules.get(entry.id);
        assertEquals(11,cold.checked);
        assertEquals("valid",cold.weeks.get(0).url);
    }
    @Test public void boundBitmap(){
        assertEquals(1,BellBitmap.sample(1200,900,4000000));
        assertEquals(4,BellBitmap.sample(5000,5000,4000000));
        assertEquals(4,BellBitmap.sample(4001,2001,2000000));
    }
    @Test public void brokenRecordDoesNotHideHealthyWeek()throws Exception{
        ScheduleStore store=ScheduleStore.get(context);
        String group=Timetable.DEFAULT_GROUP;
        Repository.Snapshot initial=new Repository.Snapshot();
        initial.checked=System.currentTimeMillis();
        LocalDate day=LocalDate.of(2026,10,19);
        for(int i=0;i<2;i++){
            Timetable.Week week=new Timetable.Week();week.url="w"+i;
            week.days.put(day.plusWeeks(i),new java.util.ArrayList<>());
            initial.weeks.add(week);
        }
        store.saveGroup(group,initial,true);
        byte[] bad={1,2,3};
        store.rows.write(java.util.Collections.singletonMap("group/"+group,java.util.Collections.singletonMap("w1",bad)));
        store.rows.write(java.util.Collections.singletonMap("bells",java.util.Collections.singletonMap("current",bad)));
        ScheduleStore.close();
        Repository.Snapshot result=Repository.read(context);
        assertEquals(1,result.weeks.size());assertEquals("w0",result.weeks.get(0).url);
        assertEquals(0,result.checked);assertNull(result.bells);
        store=ScheduleStore.get(context);
        store.rows.write(java.util.Collections.singletonMap("status/"+group,java.util.Collections.singletonMap("check",bad)));
        ScheduleStore.close();
        assertEquals(1,Repository.read(context).weeks.size());
    }
    @Test public void retiredBrokenRowMustNotKeepTeacherStaleAfterRepair()throws Exception{
        ScheduleStore store=ScheduleStore.get(context);
        Teachers.Entry entry=new Teachers.Entry();entry.id="cp5.htm";entry.name="Иванов И.И.";
        Teachers.State catalog=ScheduleStore.edit(store.teacher(null));
        catalog.entries=new java.util.LinkedHashMap<>();catalog.entries.put(entry.id,entry);
        store.saveCatalogue(catalog);
        Teachers.Schedule saved=new Teachers.Schedule();saved.checked=11;
        Teachers.Week week=new Teachers.Week();week.url="valid";week.name=entry.name;
        week.days.put(LocalDate.of(2026,12,21),new ArrayList<>());saved.weeks.add(week);
        store.saveTeacher(entry.id,saved,null);
        store.rows.write(Collections.singletonMap("teacher/"+entry.id,Collections.singletonMap("retired",new byte[]{3,1})));
        ScheduleStore.close();
        store=ScheduleStore.get(context);
        Teachers.Schedule healthy=store.teacher(entry.id).schedules.get(entry.id);
        assertEquals(1,healthy.weeks.size());assertEquals(0,healthy.checked);
        Teachers.Schedule updated=new Teachers.Schedule();updated.weeks.addAll(healthy.weeks);updated.checked=22;
        store.saveTeacher(entry.id,updated,null);
        ScheduleStore.close();
        store=ScheduleStore.get(context);
        assertEquals(22,store.teacher(entry.id).schedules.get(entry.id).checked);
        assertEquals(Collections.singleton("valid"),store.rows.read("teacher/"+entry.id).keySet());
    }
    @Test public void teacherIsolationAndRetryAfterRestart()throws Exception{
        ScheduleStore store=ScheduleStore.get(context);
        String id="cp1.htm",owner="Первый П.П.";
        Teachers.State catalogue=ScheduleStore.edit(store.teacher(null));
        Teachers.Entry entry=new Teachers.Entry();entry.name=owner;entry.id=id;
        catalogue.entries=new java.util.LinkedHashMap<>();catalogue.entries.put(id,entry);
        store.saveCatalogue(catalogue);
        Teachers.Schedule s=new Teachers.Schedule();
        Teachers.Week week=new Teachers.Week();week.url="teacher";week.name=owner;
        week.days.put(LocalDate.of(2026,10,19),new java.util.ArrayList<>());
        s.weeks.add(week);s.retryUrls.add("next");
        store.saveTeacher(id,s,"failed");
        ScheduleStore.close();
        store=ScheduleStore.get(context);
        Teachers.State previous=store.teacher(id);
        assertTrue(previous.schedules.get(id).retryUrls.contains("next"));
        assertTrue(store.coolingDown(id,System.currentTimeMillis()));
        Teachers.Entry replacement=new Teachers.Entry();replacement.id=id;replacement.name="Второй В.В.";
        Teachers.State next=ScheduleStore.edit(previous);
        next.entries=new java.util.LinkedHashMap<>();next.entries.put(id,replacement);
        store.saveCatalogue(next);
        assertTrue(previous.schedules.containsKey(id));
        ScheduleStore.close();
        store=ScheduleStore.get(context);
        assertFalse(store.teacher(id).visited.contains(id));
        assertNull(store.teacher(id).schedules.get(id));
        assertTrue(store.rows.read("teacher/"+id).isEmpty());
    }
    @Test @Config(sdk={31,35}) public void batchedVisitSurvivesRestartAndNeverReplacesNewerData()throws Exception{
        ScheduleStore store=ScheduleStore.get(context);
        Teachers.State catalog=ScheduleStore.edit(store.teacher(null));
        catalog.entries=new java.util.LinkedHashMap<>();
        for(int i=1;i<=3;i++){
            Teachers.Entry entry=new Teachers.Entry();entry.id="cp"+i+".htm";entry.name="Преподаватель "+i;
            catalog.entries.put(entry.id,entry);
        }
        catalog.checked=10;
        store.saveCatalogue(catalog);
        ArrayList<ScheduleStore.Check> checks=new ArrayList<>();
        for(Teachers.Entry entry:catalog.entries.values()){
            Teachers.Week week=new Teachers.Week();week.url=entry.id;week.name=entry.name;
            week.days.put(LocalDate.of(2026,10,19),new ArrayList<>());
            Teachers.Schedule old=new Teachers.Schedule();old.weeks.add(week);old.checked=11;
            store.saveTeacher(entry.id,old,null);
            Teachers.Schedule updated=new Teachers.Schedule();updated.weeks.add(week);updated.checked=22;
            updated.lastChanged=true;
            checks.add(new ScheduleStore.Check(entry,old,updated));
        }
        Teachers.State prior=store.teacher(null);
        Teachers.Schedule manual=new Teachers.Schedule();
        manual.weeks.addAll(prior.schedules.get("cp1.htm").weeks);manual.checked=33;
        store.saveTeacher("cp1.htm",manual,null);
        assertEquals(2,store.saveChecks(checks));
        assertEquals(11,prior.schedules.get("cp2.htm").checked);
        assertSame(manual,store.teacher(null).schedules.get("cp1.htm"));
        byte[] damaged=store.rows.read("visits").get("cp3.htm");
        assertTrue(damaged.length<64);
        damaged[5]^=1;
        store.rows.write(Collections.singletonMap("visits",Collections.singletonMap("cp3.htm",damaged)));
        ScheduleStore.close();
        store=ScheduleStore.get(context);
        assertEquals(10,store.teacher(null).checked);
        assertEquals(33,store.teacher("cp1.htm").schedules.get("cp1.htm").checked);
        assertEquals(22,store.teacher("cp2.htm").schedules.get("cp2.htm").checked);
        Teachers.Schedule recovered=store.teacher("cp3.htm").schedules.get("cp3.htm");
        assertEquals(0,recovered.checked);
        assertEquals(1,recovered.weeks.size());
    }
}
