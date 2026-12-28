package ru.mkeiit.schedule;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.*;
import org.jsoup.nodes.*;

public final class Teachers {
    private static final java.util.regex.Pattern UPDATED=Pattern.compile("Обновлено:\\s*(\\d{2}\\.\\d{2}\\.\\d{4}\\s+в\\s+\\d{2}:\\d{2})");
    private static final java.util.regex.Pattern DATE_PREFIX=Pattern.compile("^(\\d{2}\\.\\d{2}\\.\\d{4})");
    private static final Pattern TEACHER_HEADING=Pattern.compile("(?iu)^Преподаватель\\s*:\\s*(.+)$");
    private static final Pattern TEACHER_PAGE=Pattern.compile("cp\\d+\\.htm");
    private static final Pattern NUMBER=Pattern.compile("[0-9]\\d?");
    public static class Entry implements Serializable {
        private static final long serialVersionUID=1L;
        public String id,name;
        public TreeMap<LocalDate,String> urls=new TreeMap<>();
    }
    public static class Lesson implements Serializable {
        private static final long serialVersionUID=1L;
        public int number;
        public String group,subject,room;
        Lesson(int number,String group,String subject,String room){this.number=number;this.group=group;this.subject=subject;this.room=room;}
    }
    public static class Week implements Serializable {
        private static final long serialVersionUID=1L;
        public String name,url,updated,fingerprint;
        public LocalDate start;
        public TreeMap<LocalDate,List<Lesson>> days=new TreeMap<>();
    }
    public static class Schedule implements Serializable {
        private static final long serialVersionUID=1L;
        public long checked;
        public boolean lastChanged;
        public transient Set<String> retryUrls=new HashSet<>();
        public List<Week> weeks=new ArrayList<>();
    }
    public static class State implements Serializable {
        private static final long serialVersionUID=1L;
        public long checked,revision;
        public String error="";
        public HashMap<String,String> catalogueHashes=new HashMap<>();
        public HashMap<LocalDate,String> catalogueUrls=new HashMap<>();
        public LinkedHashMap<String,Entry> entries=new LinkedHashMap<>();
        public HashMap<String,Schedule> schedules=new HashMap<>();
        public HashMap<String,String> errors=new HashMap<>();
        public LinkedHashSet<String> visited=new LinkedHashSet<>();
    }
    public static String listUrl(Document groupIndex){
        for(Element a:groupIndex.select("a[href]")){
            String url=a.absUrl("href");
            java.net.URI address=Timetable.trustedAddress(url);
            if(address!=null && address.getPath().endsWith("/cp.htm"))return url;
        }
        throw new IllegalArgumentException("На сайте не найден список преподавателей");
    }
    public static List<Entry> entries(Document document,LocalDate week){
        Element heading=document.selectFirst("h1"),table=document.selectFirst("table.inf");
        if(heading==null || !heading.text().contains("Список преподавателей") || table==null)throw new IllegalArgumentException("Изменился список преподавателей");
        List<Entry> result=new ArrayList<>();Map<String,String> found=new HashMap<>();
        Timetable.PublicationLinks pages=new Timetable.PublicationLinks();
        for(Element a:table.select("a[href]")){
            String url=pages.resolve(a);
            java.net.URI address=Timetable.trustedAddress(url);if(address==null)continue;
            String path=address.getPath();String id=path.substring(path.lastIndexOf('/')+1);
            if(!TEACHER_PAGE.matcher(id).matches())continue;
            String name=a.text().trim();
            if(name.isEmpty())continue;
            String previous=found.put(id,name);
            if(previous!=null){
                if(!sameName(previous,name))throw new IllegalArgumentException("У ссылки два разных преподавателя");
                continue;
            }
            Entry entry=new Entry();entry.id=id;entry.name=name;entry.urls.put(week,url);result.add(entry);
        }
        if(result.isEmpty())throw new IllegalArgumentException("Список преподавателей пуст");
        return result;
    }
    /** Expands both rowspan and colspan, keeping source-cell identity to avoid duplicate lessons. */
    private static List<List<Element>> grid(Element table){
        List<List<Element>> grid=new ArrayList<>();int r=0;
        for(Element row:table.getElementsByTag("tr")){
            if(r>=512)throw new IllegalArgumentException("Слишком большая таблица преподавателя");
            while(grid.size()<=r)grid.add(new ArrayList<>());
            int c=0;
            for(int index=0,n=row.childrenSize();index<n;index++){
                Element cell=row.child(index);
                if(!cell.tagName().equals("td") && !cell.tagName().equals("th"))continue;
                while(c<grid.get(r).size() && grid.get(r).get(c)!=null)c++;
                int rows=span(cell,"rowspan"),columns=span(cell,"colspan");
                if(c+columns>32 || r+rows>512)throw new IllegalArgumentException("Изменился размер таблицы преподавателя");
                for(int y=r;y<r+rows;y++){
                    while(grid.size()<=y)grid.add(new ArrayList<>());
                    List<Element> line=grid.get(y);while(line.size()<c+columns)line.add(null);
                    for(int x=c;x<c+columns;x++){if(line.get(x)!=null)throw new IllegalArgumentException("Пересекающиеся ячейки расписания");line.set(x,cell);}
                }
                c+=columns;
            }
            r++;
        }
        if(grid.size()!=r)throw new IllegalArgumentException("Неполная таблица преподавателя");
        return grid;
    }
    private static int span(Element cell,String attr){int n=cell.hasAttr(attr)?Integer.parseInt(cell.attr(attr)):1;if(n<1 || n>100)throw new IllegalArgumentException("Некорректная ячейка");return n;}
    static boolean sameName(String a,String b){
        if(a==null || b==null)return false;
        if(a.equals(b))return true;
        return a.replace('\u00a0',' ').trim().replaceAll("\\s+"," ")
            .equalsIgnoreCase(b.replace('\u00a0',' ').trim().replaceAll("\\s+"," "));
    }
    public static Week parse(Document document,String url,String expectedName){
        return parse(document,url,expectedName,null);
    }
    static Week parse(Document document,String url,String expectedName,LocalDate start){
        Element heading=document.selectFirst("h1"),table=document.selectFirst("table.inf");
        Matcher name=TEACHER_HEADING.matcher(heading==null?"":heading.text().replace('\u00a0',' ').trim());
        if(!name.matches() || !sameName(name.group(1),expectedName) || table==null)
            throw new IllegalArgumentException("Не та страница преподавателя или изменился её формат");
        Week week=new Week();week.name=expectedName;week.url=url;week.updated="";week.start=start;
        Matcher updated=UPDATED.matcher(document.text());
        if(updated.find())week.updated=updated.group(1);
        Element lastDate=null;
        List<Lesson> lessons=null;
        Matcher date=DATE_PREFIX.matcher(""),pair=NUMBER.matcher("");
        for(List<Element> row:grid(table)){
            if(row.isEmpty() || row.get(0)==null)continue;
            // Each rowspan points back to the same date cell.
            if(row.get(0)!=lastDate){
                lastDate=row.get(0);
                if(!date.reset(lastDate.text()).find()){lessons=null;continue;}
                LocalDate day=LocalDate.parse(date.group(1),Timetable.DATE);
                lessons=week.days.computeIfAbsent(day,ignored->new ArrayList<>());
            }
            if(lessons==null)continue;
            String numberText=row.size()>=3 && !row.contains(null)?row.get(1).text():"";
            if(!pair.reset(numberText).matches())
                throw new IllegalArgumentException("Неполная строка расписания преподавателя");
            int number=Integer.parseInt(numberText);
            for(int column=2;column<row.size();column++){
                Element cell=row.get(column);
                // grid() expands a colspan into contiguous references. A new
                // row may legitimately reference the very same lesson again.
                if(column>2 && cell==row.get(column-1))continue;
                String text=cell.text();
                if(text.replace('\u00a0',' ').trim().isEmpty())continue;
                String subject=cell.getElementsByClass("z3").text(),group=cell.getElementsByClass("z1").text(),
                    room=cell.getElementsByClass("z2").text();
                lessons.add(new Lesson(number,group,subject.isEmpty()?text:subject,room));
            }
        }
        if(week.days.isEmpty() || (start!=null && !Timetable.inWeek(week.days,start)))
            throw new IllegalArgumentException("Некорректные даты расписания преподавателя");
        return week;
    }
    public static boolean sameDays(Week a,Week b){
        if(a==null || b==null || !a.days.keySet().equals(b.days.keySet()))return false;
        for(LocalDate day:a.days.keySet()){
            List<Lesson> left=a.days.get(day),right=b.days.get(day);if(left.size()!=right.size())return false;
            for(int i=0;i<left.size();i++){Lesson x=left.get(i),y=right.get(i);if(x.number!=y.number || !Objects.equals(x.group,y.group) || !Objects.equals(x.subject,y.subject) || !Objects.equals(x.room,y.room))return false;}
        }
        return true;
    }
    public static boolean sameEntries(LinkedHashMap<String,Entry> a,LinkedHashMap<String,Entry> b){
        if(a==b)return true;
        if(a.size()!=b.size())return false;
        Iterator<String> other=b.keySet().iterator();
        for(String id:a.keySet())if(!id.equals(other.next()))return false;
        for(String id:a.keySet()){Entry x=a.get(id),y=b.get(id);if(!Objects.equals(x.name,y.name) || !x.urls.equals(y.urls))return false;}
        return true;
    }
    // The catalogue can start on Monday even if the first published lesson is on Wednesday.
    static Week publishedWeek(Schedule schedule,LocalDate start,String owner){
        if(schedule!=null)for(Week week:schedule.weeks){
            if(sameName(owner,week.name) && (start.equals(week.start)
                    || week.start==null && Timetable.inWeek(week.days,start)))return week;
        }
        return null;
    }
    public static Week week(Schedule schedule,LocalDate day){if(schedule!=null)for(Week week:schedule.weeks)if(week.days.containsKey(day))return week;return null;}
    public static List<Lesson> lessons(Schedule schedule,LocalDate day){Week w=week(schedule,day);return w==null?Collections.emptyList():w.days.get(day);}
}
