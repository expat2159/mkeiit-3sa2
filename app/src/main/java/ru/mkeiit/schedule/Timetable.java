package ru.mkeiit.schedule;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;
import org.jsoup.nodes.*;

public final class Timetable {
    private static final java.util.regex.Pattern LINK=Pattern.compile("/(\\d{2}\\.\\d{2}\\.\\d{2})-\\d{2}\\.\\d{2}\\.\\d{2}/cg\\.htm(?:$|[?#])");
    private static final java.util.regex.Pattern UPDATED=Pattern.compile("Обновлено:\\s*(\\d{2}\\.\\d{2}\\.\\d{4}\\s+в\\s+\\d{2}:\\d{2})");
    private static final java.util.regex.Pattern DATE_PREFIX=Pattern.compile("^(\\d{2}\\.\\d{2}\\.\\d{4})");
    private static final Pattern GROUP_HEADING=Pattern.compile("(?iu)^Группа\\s*:\\s*");
    private static final org.jsoup.select.Evaluator SUBJECT=new org.jsoup.select.Evaluator.Class("z1");
    private static final Pattern GROUP_PAGE=Pattern.compile("(?i).*/cg[0-9]+\\.htm(?:[?#].*)?");
    private static final Pattern NUMBER=Pattern.compile("[1-9]\\d?");
    public static final String DEFAULT_GROUP = "3СА2";
    public static final String SOURCE = "https://mkeiit.ru/?page_id=2699";
    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.uuuu",Locale.ROOT)
        .withResolverStyle(java.time.format.ResolverStyle.STRICT);
    public static class Week implements Serializable {
        private static final long serialVersionUID = 1L;
        public String url, updated, fingerprint;
        public LocalDate start;
        public TreeMap<LocalDate, List<Lesson>> days = new TreeMap<>();
    }
    public static class Lesson implements Serializable {
        private static final long serialVersionUID = 1L;
        public int number, subgroup; // 0 = entire group
        public String subject, room, teacher;
        public Lesson(int n, int g, String s, String r, String t) {
            number=n; subgroup=g; subject=s; room=r; teacher=t;
        }
    }
    public static TreeMap<LocalDate,String> weeks(Document doc) {
        TreeMap<LocalDate,String> result = new TreeMap<>();
        for (Element a: doc.select("a[href]")) {
            String url = a.absUrl("href");
            Matcher m=LINK.matcher(url);
            if (m.find() && trusted(url)) {
                String d=m.group(1);
                try { result.put(LocalDate.parse(d.substring(0,6)+"20"+d.substring(6),DATE),url); }
                catch (RuntimeException ignored) { }
            }
        }
        return result;
    }
    /** Current (or most recent past) week and every published future week. */
    public static List<LocalDate> selectedWeeks(NavigableMap<LocalDate,String> weeks,LocalDate monday) {
        return RefreshOrder.weeks(weeks,monday,null);
    }
    public static boolean trusted(String url) {return trustedAddress(url)!=null;}
    static java.net.URI trustedAddress(String url) {
        if(url==null)return null;
        try {
            java.net.URI u=java.net.URI.create(url);
            if("https".equals(u.getScheme()) && "mkeiit.ru".equalsIgnoreCase(u.getHost())
                    && u.getUserInfo()==null && (u.getPort()==-1 || u.getPort()==443))return u;
        } catch(IllegalArgumentException ignored) {}
        return null;
    }
    // College indexes contain dozens of sibling files. Let Jsoup resolve the
    // first one per base URI, and always use it for nontrivial relative URLs.
    // Every resolved URL still goes through the same origin check.
    static final class PublicationLinks {
        private static final Pattern FILE=Pattern.compile("c[gp][0-9]+\\.htm");
        private final Matcher file=FILE.matcher("");
        private String base,directory;
        String resolve(Element link){
            String href=link.attr("href");
            if(!file.reset(href).matches())return link.absUrl("href");
            String source=link.baseUri();
            if(directory!=null && source.equals(base))return directory+href;
            String url=link.absUrl("href");
            if(url.endsWith("/"+href)){
                base=source;
                directory=url.substring(0,url.length()-href.length());
            }
            return url;
        }
    }
    public static Map<String,String> groups(Document doc) {
        Map<String,String> links=new LinkedHashMap<>();
        PublicationLinks pages=new PublicationLinks();
        for(Element a:doc.select("a[href]")) {
            String url=pages.resolve(a);
            String name=a.text().trim();
            if(!name.isEmpty() && trusted(url) && GROUP_PAGE.matcher(url).matches())
                links.put(name,url);
        }
        return links;
    }
    public static String groupUrl(Document doc) {
        String url=groups(doc).get(DEFAULT_GROUP);
        if(url==null)throw new IllegalArgumentException("Группа "+DEFAULT_GROUP+" не найдена на сайте");
        return url;
    }
    public static Week parse(Document doc, String url) {
        return parse(doc,url,DEFAULT_GROUP);
    }
    public static Week parse(Document doc, String url, String group) {
        return parse(doc,url,group,null);
    }
    /** Jsoup closes open tags at EOF. Reject interrupted network tables before parsing. */
    static void requireTableEnd(byte[] html) {
        checkTables(html,true);
    }
    // Indexes may also be lists of links. When they contain a table its closing
    // tag must match the opening one, including nested and preceding tables.
    static void checkTables(byte[] html,boolean required){
        if(html==null)throw new IllegalArgumentException("Отсутствует содержимое страницы");
        int depth=0;
        boolean found=false;
        for(int i=0;i+6<html.length;i++){
            if(html[i]!='<')continue;
            if(html[i+1]=='!' && html[i+2]=='-' && html[i+3]=='-'){
                i+=4;
                while(i+2<html.length && !(html[i]=='-' && html[i+1]=='-' && html[i+2]=='>'))i++;
                i+=2;continue;
            }
            boolean closing=html[i+1]=='/';
            int j=i+(closing?2:1);
            if(j+5>=html.length || (html[j]|32)!='t' || (html[j+1]|32)!='a' || (html[j+2]|32)!='b'
                    || (html[j+3]|32)!='l' || (html[j+4]|32)!='e')continue;
            j+=5;
            if(html[j]!='>' && !Character.isWhitespace(html[j]))continue;
            if(!closing){depth++;found=true;continue;}
            while(j<html.length && Character.isWhitespace(html[j]))j++;
            if(j<html.length && html[j]=='>' && depth>0)depth--;
        }
        if(depth!=0 || required && !found)throw new IllegalArgumentException("Загрузка таблицы прервалась");
    }
    static boolean inWeek(NavigableMap<LocalDate,?> days,LocalDate start){
        return days!=null && !days.isEmpty() && !days.firstKey().isBefore(start) && days.lastKey().isBefore(start.plusWeeks(1));
    }
    static Week parse(Document doc,String url,String group,LocalDate start) {
        Element heading=doc.selectFirst("h1");
        if(heading==null || !GROUP_HEADING.matcher(heading.text()).replaceFirst("").trim().equalsIgnoreCase(group))
            throw new IllegalArgumentException("Страница другой группы");
        Element table=doc.selectFirst("table.inf");
        if(table==null) throw new IllegalArgumentException("Изменился формат таблицы расписания");
        Week week=new Week(); week.url=url; week.updated="";week.start=start;
        Matcher updated=UPDATED.matcher(doc.text());
        if(updated.find()) week.updated=updated.group(1);
        LocalDate day=null;
        int remaining=0;
        List<Element> cells=new ArrayList<>(4);
        Matcher date=DATE_PREFIX.matcher(""),pair=NUMBER.matcher("");
        for(Element row:table.getElementsByTag("tr")) {
            cells.clear();
            for(int j=0,n=row.childrenSize();j<n;j++){
                Element child=row.child(j);
                if(child.tagName().equals("td"))cells.add(child);
            }
            if(cells.isEmpty()) continue;
            int i=0;
            String firstText=cells.get(0).text();
            if(date.reset(firstText).find()) {
                if(remaining>0)throw new IllegalArgumentException("Неполный день в расписании");
                Element first=cells.get(0);
                remaining=first.hasAttr("rowspan")?Integer.parseInt(first.attr("rowspan")):1;
                if(remaining<1 || remaining>99)throw new IllegalArgumentException("Некорректное число пар");
                day=LocalDate.parse(date.group(1),DATE); i++;
                if(week.days.put(day,new ArrayList<>())!=null)throw new IllegalArgumentException("Дата продублирована");
            }
            if(day==null)continue;
            String numberText=i==0?firstText:i<cells.size()?cells.get(i).text():"";
            if(!pair.reset(numberText).matches()){
                if(remaining>0)throw new IllegalArgumentException("Нет строки занятия");
                continue;
            }
            if(remaining>0)remaining--;
            int number=Integer.parseInt(numberText), column=1;
            for(i++;i<cells.size();i++) {
                Element cell=cells.get(i);
                int span=cell.hasAttr("colspan") ? Integer.parseInt(cell.attr("colspan")):1;
                if(span<1 || span>3-column) throw new IllegalArgumentException("Изменились столбцы подгрупп");
                String text=cell.text().replace('\u00a0',' ').trim();
                if(!text.isEmpty()) {
                    Element subject=cell.selectFirst(SUBJECT);
                    week.days.get(day).add(new Lesson(number,span==2 ? 0:column,
                        subject==null ? text:subject.text(),cell.getElementsByClass("z2").text(),cell.getElementsByClass("z3").text()));
                }
                column+=span;
            }
            if(column!=3)throw new IllegalArgumentException("Неполная строка занятия");
        }
        if(remaining!=0 || week.days.isEmpty() || (start!=null && !inWeek(week.days,start)))
            throw new IllegalArgumentException("Неполная таблица или даты другой недели");
        return week;
    }
    public static boolean sameDays(Week a,Week b){
        if(a==null || b==null || !a.days.keySet().equals(b.days.keySet()))return false;
        for(LocalDate day:a.days.keySet()){
            List<Lesson> left=a.days.get(day),right=b.days.get(day);if(left.size()!=right.size())return false;
            for(int i=0;i<left.size();i++){Lesson x=left.get(i),y=right.get(i);if(x.number!=y.number || x.subgroup!=y.subgroup || !Objects.equals(x.subject,y.subject) || !Objects.equals(x.room,y.room) || !Objects.equals(x.teacher,y.teacher))return false;}
        }
        return true;
    }

}
