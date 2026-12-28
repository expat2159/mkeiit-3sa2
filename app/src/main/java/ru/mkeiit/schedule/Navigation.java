package ru.mkeiit.schedule;

import android.content.Context;
import java.io.*;
import java.time.LocalDate;
import java.util.*;
import org.jsoup.nodes.Document;

/** Small, versioned cache of extracted links. Never persists a Jsoup DOM. */
final class Navigation implements Serializable {
    private static final long serialVersionUID=1L;
    private static final String VERSION="links-v1";
    String fingerprint,charset,bellUrl,bellTitle,teacherUrl;
    boolean validated;
    long checked;
    TreeMap<LocalDate,String> weeks;
    Map<String,String> groups;
    static Navigation load(Context c,String url,boolean reuse,Map<String,Navigation> verified)throws IOException{
        Navigation checked=verified.get(url);
        if(checked!=null)return checked;
        Rows db=ScheduleStore.get(c).rows;
        String key=VERSION+"/"+url;
        Navigation nav=null;
        byte[] raw=db.read(key).get("links");
        try{nav=ScheduleStore.decode(raw,Navigation.class);}catch(IOException|RuntimeException ignored){}
        if(nav!=null && (!nav.validated || (url.equals(Timetable.SOURCE)?nav.weeks==null || nav.weeks.isEmpty():nav.groups==null || nav.groups.isEmpty())))nav=null;
        if(reuse && nav!=null && Repository.fresh(nav.checked,System.currentTimeMillis()))return nav;
        ConditionalHttpCache.Resource page=CachedNetwork.fetch(c,url,3*1024*1024,nav==null?null:nav.fingerprint);
        if(nav==null || !page.fingerprint.equals(nav.fingerprint) || page.bytes!=null && !Objects.equals(page.charset,nav.charset)){
            nav=page.parse(resource->extract(resource,url));
        }
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        verified.put(url,nav);
        // Avoid another SQLite transaction on quick successive manual checks.
        long now=System.currentTimeMillis();
        if(Repository.fresh(nav.checked,now) && now-nav.checked<60000)return nav;
        nav.checked=now;
        ScheduleStore.Batch b=new ScheduleStore.Batch();b.put(key,"links",nav);
        db.write(b.data);
        return nav;
    }
    private static Navigation extract(ConditionalHttpCache.Resource page,String url)throws IOException{
        Timetable.checkTables(page.bytes,false);
        Document document=CachedNetwork.document(page,url);
        Navigation nav=new Navigation();
        nav.fingerprint=page.fingerprint;nav.charset=page.charset;nav.validated=true;
        if(url.equals(Timetable.SOURCE)){
            nav.weeks=Timetable.weeks(document);
            if(nav.weeks.isEmpty())throw new IOException("Ссылки на недели не найдены");
            try{
                Bells.Source source=Bells.find(document);nav.bellUrl=source.url;nav.bellTitle=source.title;
            }catch(IllegalArgumentException ignored){}
        }else{
            nav.groups=Timetable.groups(document);
            if(nav.groups.isEmpty())throw new IOException("Список групп не найден");
            try{nav.teacherUrl=Teachers.listUrl(document);}catch(IllegalArgumentException ignored){}
        }
        return nav;
    }
}
