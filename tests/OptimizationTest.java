package ru.mkeiit.schedule;

import android.content.Context;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.*;

public class OptimizationTest {
    static final AtomicInteger requests = new AtomicInteger();
    static void reset() {
        Rows.weeks.set(0); Rows.bytes.set(0); Rows.metadata.set(0); Rows.transactions.set(0);
        CachedNetwork.catalogueReads.set(0); requests.set(0);
    }
    static ConditionalHttpCache.Response ok(byte[] data) {
        ConditionalHttpCache.Response r = new ConditionalHttpCache.Response(200, data);
        r.etag = "\"v1\"";
        return r;
    }
    static ConditionalHttpCache.Response ok(String data) {return ok(data.getBytes(StandardCharsets.UTF_8));}
    static ConditionalHttpCache.Response unchanged(String url) {
        requests.incrementAndGet();
        return new ConditionalHttpCache.Response(304, null);
    }
    static void teachers(int n) throws Exception {
        File dir = Files.createTempDirectory("teachers").toFile();
        Context ctx = new Context(dir);
        Teachers.State seed = new Teachers.State();
        Map<String, String> html = new HashMap<>();
        LocalDate day = LocalDate.of(2026, 10, 19);
        for (String span : List.of("19.10.26-24.10.26", "26.10.26-31.10.26")) {
            String page = Files.readString(Path.of("tests/fixtures/teachers/" + span + "-cp19.htm"),
                                          Charset.forName("windows-1251"));
            for (int i=1; i<=n; i++) {
                String id = "cp" + i + ".htm";
                Teachers.Entry entry = seed.entries.computeIfAbsent(id, k -> new Teachers.Entry());
                entry.name = "Тест " + i;
                entry.id = id;
                String url = "https://mkeiit.ru/" + span + "/" + id;
                entry.urls.put(day, url);
                seed.visited.add(id);
                html.put(url, page.replace("Березин Д.В.", entry.name));
            }
            day = day.plusWeeks(1);
        }
        try (ObjectOutputStream out = new ObjectOutputStream(new FileOutputStream(new File(dir,"teachers.bin")))) {
            out.writeObject(seed);
        }
        CachedNetwork.reset(new File(dir,"http"), url -> ok(html.get(url)));
        if (TeacherRepository.refreshVisited(ctx).failed != 0) throw new AssertionError("initial");
        CachedNetwork.server = OptimizationTest::unchanged;
        reset();
        AtomicInteger events = new AtomicInteger();
        TeacherRepository.RefreshResult result = TeacherRepository.refreshVisited(ctx,s -> events.incrementAndGet());
        System.out.printf("DB bytes=%d week writes=%d metadata writes=%d transactions=%d%n",Rows.bytes.get(),Rows.weeks.get(),Rows.metadata.get(),Rows.transactions.get());
        if (result.failed != 0 || result.changed != 0 || requests.get() != 2*n) throw new AssertionError("repeat");
        if (Rows.weeks.get()!=0 || Rows.metadata.get()!=n || events.get()!=0)throw new AssertionError("Unchanged teacher payload rewritten");
        if (Rows.transactions.get()!=1 || Rows.bytes.get()>n*64L)throw new AssertionError("Teacher checks must be compact and batched");
        System.out.printf("N=%d, HTTP=%d, events=%d%n",n,requests.get(),events.get());
        if(n==40){
            CachedNetwork.server=url->ok(html.get(url).replace("МДК.02.01","Новая пара"));
            reset();
            long start=System.nanoTime();
            List<Teachers.State> changes=new ArrayList<>();
            TeacherRepository.RefreshResult updated=TeacherRepository.refreshVisited(ctx,changes::add);
            long elapsed=System.nanoTime()-start;
            if(updated.changed!=n || updated.failed!=0 || changes.isEmpty())throw new AssertionError("lost changes");
            if(changes.size()>2+elapsed/TimeUnit.MILLISECONDS.toNanos(50))throw new AssertionError("unbounded UI notifications");
            Teachers.State last=changes.get(changes.size()-1);
            if(last.schedules.size()!=n || last.schedules.values().stream().anyMatch(schedule->
                    schedule.weeks.stream().flatMap(w->w.days.values().stream()).flatMap(List::stream)
                        .noneMatch(l->l.subject.equals("Новая пара"))))throw new AssertionError("stale last publication");
            System.out.printf("Changed teachers=%d, progress notifications=%d, transactions=%d%n",
                n,changes.size(),Rows.transactions.get());
            if(Rows.transactions.get()>changes.size()+(n+15)/16)
                throw new AssertionError("each changed teacher is still committed separately");
        }
        if(n==1){
            Teachers.Schedule original=TeacherRepository.read(ctx,"cp1.htm").schedules.get("cp1.htm");
            LocalDate other=original.weeks.get(1).start;
            Teachers.Schedule selected=TeacherRepository.refreshOne(ctx,"cp1.htm",true,other,false).schedules.get("cp1.htm");
            if(original.weeks!=selected.weeks)throw new AssertionError("an unchanged preferred week invalidated the schedule");
            CachedNetwork.server=url->{
                if(url.contains("26.10.26-31.10.26"))throw new IOException("second week unavailable");
                return ok(html.get(url).replace("МДК.02.01","Новая пара"));
            };
            if(TeacherRepository.refreshVisited(ctx).failed!=1)throw new AssertionError("partial teacher");
            Teachers.Schedule partial=TeacherRepository.read(ctx).schedules.get("cp1.htm");
            if(partial.weeks.size()!=2 || partial.weeks.stream().flatMap(w->w.days.values().stream())
                .flatMap(List::stream).noneMatch(l->l.subject.equals("Новая пара")))throw new AssertionError("lost valid teacher week");
            reset();
            CachedNetwork.server=OptimizationTest::unchanged;
            if(TeacherRepository.refreshVisited(ctx,null,true).failed!=0 || requests.get()!=1)throw new AssertionError("teacher retry");
        }
    }
    static void groups() throws Exception {
        File dir = Files.createTempDirectory("groups").toFile();
        Context ctx = new Context(dir);
        StringBuilder index = new StringBuilder("<div class=sp-wrap><div class=sp-head>Расписание звонков</div><div class=sp-body><a href='https://mkeiit.ru/b.png'>Звонки</a></div></div>");
        LocalDate monday = LocalDate.now(ZoneId.of("Europe/Moscow")).with(DayOfWeek.MONDAY);
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd.MM.yy");
        Map<String,String> pages = new HashMap<>();
        for (int i=0; i<5; i++) {
            LocalDate d = monday.plusWeeks(i);
            String base = "https://mkeiit.ru/" + fmt.format(d) + "-" + fmt.format(d.plusDays(5)) + "/";
            index.append("<a href='" + base + "cg.htm'>Неделя</a>");
            pages.put(base+"cg.htm","<a href='cg1.htm'>3СА2</a><a href='cg2.htm'>2Б1</a><a href='cp.htm'>Преподаватели</a>");
            pages.put(base+"cg1.htm","<h1>Группа: 3СА2</h1><table class=inf><tr><td>" + d.format(DateTimeFormatter.ofPattern("dd.MM.uuuu")) + "</td><td>1</td><td colspan=2>Пара</td></tr></table>");
            pages.put(base+"cg2.htm",pages.get(base+"cg1.htm").replace("3СА2","2Б1"));
            pages.put(base+"cp.htm","<h1>Список преподавателей</h1><table class=inf><tr><td><a href='cp1.htm'>Первый П.П.</a></td></tr></table>");
        }
        pages.put(Timetable.SOURCE,index.toString());
        CachedNetwork.reset(new File(dir,"http"),url -> url.endsWith(".png") ? ok(new byte[1048576]) : ok(pages.get(url)));
        reset();
        Repository.Snapshot initial = Repository.refresh(ctx);
        if (initial.weeks.size()!=5 || initial.bells==null) throw new AssertionError("groups");
        if(Rows.weeks.get()!=5)throw new AssertionError("initial writes");
        reset();
        CachedNetwork.server=url->{
            if(!url.endsWith("cg2.htm"))throw new IOException("unnecessary shared request");
            requests.incrementAndGet();
            return ok(pages.get(url));
        };
        Repository.Snapshot other=Repository.automatic(ctx,"2Б1",monday,null,null);
        if(other.weeks.size()!=5 || requests.get()!=5 || other.retryAt!=0 || other.bells!=initial.bells)
            throw new AssertionError("new group did not reuse fresh common resources");
        System.out.println("PASS: new group fetched only 5 missing week pages");
        CachedNetwork.server = OptimizationTest::unchanged;
        reset();
        AtomicInteger events = new AtomicInteger();
        Repository.Snapshot same = Repository.refresh(ctx,monday,s -> events.incrementAndGet(),s -> {});
        System.out.printf("warm group DB bytes=%d week writes=%d metadata writes=%d%n",Rows.bytes.get(),Rows.weeks.get(),Rows.metadata.get());
        if (!"Изменений нет".equals(same.syncMessage)) throw new AssertionError("groups repeat");
        if(events.get()!=0 || requests.get()!=17 || Rows.weeks.get()!=0)throw new AssertionError("warm writes");
        if(CachedNetwork.catalogueReads.get()!=0)throw new AssertionError("Warm 304 reopened a parsed teacher catalogue");
        CachedNetwork.server = url -> {
            if (url.contains("/"+fmt.format(monday)+"-") && url.endsWith("cg1.htm")) throw new IOException("offline");
            return unchanged(url);
        };
        Repository.Snapshot partial = Repository.refresh(ctx);
        System.out.printf("partial: checked advanced=%b, retained weeks=%d, status=%s%n",
                partial.checked>same.checked,partial.weeks.size(),partial.syncMessage);

        if(partial.checked!=same.checked || partial.retryAt==0 || partial.weeks.size()!=5)throw new AssertionError("bad retry status");
        reset();
        CachedNetwork.server=OptimizationTest::unchanged;
        Repository.Snapshot recovered=Repository.automatic(ctx,"3СА2",monday,null,null);
        if(recovered.retryAt!=0 || requests.get()>2)throw new AssertionError("retried unaffected weeks");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CachedNetwork.server = url -> {
            if (url.endsWith(".png")) {
                started.countDown();
                try { if (!release.await(10,TimeUnit.SECONDS)) throw new IOException("timeout"); }
                catch (InterruptedException e) { throw new InterruptedIOException(); }
            }
            return unchanged(url);
        };
        reset();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Repository.Snapshot> a = pool.submit(() -> Repository.refresh(ctx));
            if (!started.await(10,TimeUnit.SECONDS)) throw new AssertionError("no image request");
            CountDownLatch second = new CountDownLatch(1);
            Future<Repository.Snapshot> b = pool.submit(() -> {
                second.countDown();
                return Repository.refresh(ctx);
            });
            if (!second.await(10,TimeUnit.SECONDS)) throw new AssertionError("no second worker");
            Thread.sleep(100);
            release.countDown();
            a.get(10,TimeUnit.SECONDS);
            b.get(10,TimeUnit.SECONDS);
            if(requests.get()!=17)throw new AssertionError("duplicate refresh");
            System.out.printf("two concurrent refreshes, HTTP=%d%n",requests.get());
        } finally {release.countDown();pool.shutdownNow();}
    }
    public static void main(String[] args) throws Exception {
        groups();
        for (int n : new int[]{1, 5, 10, 20, 40, 100}) teachers(n);
    }
}
