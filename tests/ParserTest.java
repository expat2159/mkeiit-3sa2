import ru.mkeiit.schedule.Timetable;
import org.jsoup.Jsoup;
import java.io.File;
import java.time.LocalDate;
import java.util.*;

public class ParserTest {
    static void check(boolean value,String why) { if(!value) throw new AssertionError(why); }
    public static void main(String[] args) throws Exception {
        String base="https://mkeiit.ru/wp-content/uploads/2025/raspisanie/19.10.26-24.10.26/";
        TreeMap<LocalDate,String> links=Timetable.weeks(Jsoup.parse(new File("tests/fixtures/index.html"),null,Timetable.SOURCE));
        check(links.size()==9,"Discover all published weeks");
        TreeMap<LocalDate,String> published=new TreeMap<>();
        for(int day:new int[]{2,9,16,23})published.put(LocalDate.of(2026,11,day),"week"+day);
        check(Timetable.selectedWeeks(published,LocalDate.of(2026,11,2)).equals(new ArrayList<>(published.keySet())),"All published future weeks included, including 16 November");
        check(Timetable.selectedWeeks(published,LocalDate.of(2026,11,9)).equals(new ArrayList<>(published.tailMap(LocalDate.of(2026,11,9),true).keySet())),"Keep current and future weeks, omit older weeks");
        check(Timetable.selectedWeeks(published,LocalDate.of(2026,10,26)).size()==4,"All future weeks when no current week");
        check(Timetable.selectedWeeks(published,LocalDate.of(2026,11,30)).equals(Collections.singletonList(LocalDate.of(2026,11,23))),"Keep latest when no upcoming week");
        check(Timetable.selectedWeeks(new TreeMap<>(),LocalDate.of(2026,11,2)).isEmpty(),"Empty publication");
        check(links.get(LocalDate.of(2026,10,19)).equals(base+"cg.htm"),"Current week URL");
        check(Timetable.groupUrl(Jsoup.parse(new File("tests/fixtures/groups.html"),null,base+"cg.htm")).equals(base+"cg557.htm"),"Find group by text");
        Map<String,String> groups=Timetable.groups(Jsoup.parse(new File("tests/fixtures/groups.html"),null,base+"cg.htm"));
        check(groups.size()==39 && (base+"cg518.htm").equals(groups.get("2П1,4")),"All group links, including comma names");
        check(Timetable.groups(Jsoup.parse("<a href='https://example.org/cg518.htm'>2П1,4</a><a href='cp1.htm'>Teacher</a>",base)).isEmpty(),"Skip external and non-group links");
        Timetable.Week week=Timetable.parse(Jsoup.parse(new File("tests/fixtures/group-windows1251.html"),null,base+"cg557.htm"),base+"cg557.htm");
        check(week.days.size()==7,"Seven dated days");
        check(week.updated.equals("20.10.2026 в 15:14"),"Site update timestamp");
        List<Timetable.Lesson> monday=week.days.get(LocalDate.of(2026,10,19));
        check(monday.size()==4,"Empty cells skipped, four subgroup lessons");
        check(monday.get(0).number==2 && monday.get(0).subgroup==1,"First subgroup");
        check(monday.get(3).number==4 && monday.get(3).subgroup==2,"Empty first subgroup retains column");
        check(monday.get(0).teacher.equals("Березин Д.В.") && monday.get(0).room.equals("311"),"Windows-1251, teacher and room");
        List<Timetable.Lesson> wednesday=week.days.get(LocalDate.of(2026,10,21));
        check(wednesday.size()==6 && wednesday.get(0).subgroup==0,"Colspan = whole group");
        check(week.days.get(LocalDate.of(2026,10,25)).isEmpty(),"Sunday genuinely empty");
        Timetable.Week next=Timetable.parse(Jsoup.parse(new File("tests/fixtures/next-week.html"),null,base),base);
        check(next.days.firstKey().equals(LocalDate.of(2026,10,26)),"Next week dates");
        check(!Timetable.trusted("http://mkeiit.ru/a") && !Timetable.trusted("https://mkeiit.ru.evil.test/a"),"Source origin restricted");
        check(!Timetable.trusted("https://mkeiit.ru@evil.test/a"),"User info rejected");
        boolean rejected=false;
        try { Timetable.parse(Jsoup.parse("<h1>Группа: 3СА1</h1><table class=inf></table>"),base); }
        catch(IllegalArgumentException e) { rejected=true; }
        check(rejected,"Do not cache another group");
        Map<String,String> examples=Timetable.groups(Jsoup.parse("<a href='cg1.htm'>А</a><a href='cg2.htm'>Б</a>"
            +"<a href='/other/cg3.htm?x=3'>В</a><a href='//elsewhere.invalid/cg4.htm'>Г</a>"
            +"<a href='CG5.HTM'>Д</a><a href='cg6.htm#name'>Е</a>",base+"cg.htm"));
        check(examples.size()==5 && examples.get("Б").equals(base+"cg2.htm")
            && examples.get("В").equals("https://mkeiit.ru/other/cg3.htm?x=3")
            && examples.get("Д").equals(base+"CG5.HTM") && examples.get("Е").equals(base+"cg6.htm#name"),
            "Resolve ordinary and exceptional group links with the original base and origin rules");
        Timetable.Week mixed=Timetable.parse(Jsoup.parse("<h1>Группа: 3СА2</h1><table class=inf>"
            +"<tr><th>Дата</th><th>Пара</th></tr><tr><td rowspan=2>21.10.2026</td><td>1</td>"
            +"<td colspan=2>Семинар</td></tr><tr><td>2</td><td>&nbsp;</td><td>"
            +"<b class=z1>Предмет</b><i class=z2>201</i><i class=z2>202</i></td></tr></table>"),base);
        List<Timetable.Lesson> day=mixed.days.get(LocalDate.of(2026,10,21));
        check(day.size()==2 && day.get(0).subject.equals("Семинар") && day.get(1).subgroup==2
            && day.get(1).room.equals("201 202"),"Unstyled lessons, empty subgroup and multiple rooms");
        System.out.println("PASS: real site discovery, charset, 2 weeks, dates, empty cells, subgroups, teachers, rooms, source validation");
    }
}
