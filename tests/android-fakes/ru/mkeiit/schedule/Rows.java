package ru.mkeiit.schedule;

import android.content.Context;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Mirrors the SQLite record boundary. Counters measure payloads, not filesystem traffic. */
final class Rows {
    static final AtomicLong weeks=new AtomicLong(),bytes=new AtomicLong(),metadata=new AtomicLong(),transactions=new AtomicLong();
    final AtomicLong teacherReads=new AtomicLong();
    boolean failNextTeacherWrite;
    private final Map<String,Map<String,byte[]>> records=new HashMap<>();
    Rows(Context context){}
    synchronized Map<String,byte[]> read(String owner) {
        if(owner.startsWith("teacher/"))teacherReads.incrementAndGet();
        return new LinkedHashMap<>(records.getOrDefault(owner,Collections.emptyMap()));
    }
    synchronized List<String> keys(String owner){
        return new ArrayList<>(records.getOrDefault(owner,Collections.emptyMap()).keySet());
    }
    synchronized void write(Map<String,Map<String,byte[]>> batch) {
        transactions.incrementAndGet();
        if(failNextTeacherWrite && batch.keySet().stream().anyMatch(owner->owner.startsWith("teacher/"))){
            failNextTeacherWrite=false;
            throw new IllegalStateException("simulated write failure");
        }
        batch.forEach((owner,items)->items.forEach((key,value)->{
            Map<String,byte[]> section=records.computeIfAbsent(owner,k->new LinkedHashMap<>());
            if(value==null)section.remove(key);
            else {
                if(owner.startsWith("group/")||owner.startsWith("teacher/"))weeks.incrementAndGet();
                else metadata.incrementAndGet();
                bytes.addAndGet(value.length);
                section.put(key,value);
            }
        }));
    }
    List<String> owners(String prefix){List<String> result=new ArrayList<>();for(String owner:records.keySet())if(owner.startsWith(prefix))result.add(owner);return result;}
    void close(){}
}
