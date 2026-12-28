package ru.mkeiit.schedule;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.time.LocalDate;
import java.util.zip.CRC32;

/** Process cache. Published states are immutable by convention, updates use copy-on-write. */
final class ScheduleStore {
    private static ScheduleStore current;
    final File dir;
    final Rows rows;
    private final Map<String,Repository.Snapshot> groups=new LinkedHashMap<String,Repository.Snapshot>(4,.75f,true){
        private static final long serialVersionUID=1L;
        protected boolean removeEldestEntry(Map.Entry<String,Repository.Snapshot> e){return size()>4;}
    };
    private Bells.Image bells;
    private Teachers.State teachers;
    private final Map<String,Visit> visits=new HashMap<>();
    private final Map<String,PendingChecks> pendingVisits=new HashMap<>();
    private boolean bellsLoaded;
    private ScheduleStore(Context c){dir=c.getFilesDir();rows=new Rows(c);}
    static synchronized ScheduleStore get(Context c){
        if(current==null || !current.dir.equals(c.getFilesDir()))current=new ScheduleStore(c);
        return current;
    }
    static synchronized void close(){
        if(current!=null)current.rows.close();
        current=null;
    }
    // A standard serialized week followed by an optional, fixed-size trailer.
    // Older readers still read the same first object. Background checks can
    // verify its bytes, owner, URL and publication date without constructing
    // the entire lesson tree. A CRC is for accidental damage, not authentication.
    private static final class WeekStamp {
        static final int VERSION=0x574b5331, HASH=64, SIZE=Integer.BYTES+HASH+Integer.BYTES;
        static int checksum(byte[] bytes,String owner,String url,java.time.LocalDate start){
            CRC32 crc=new CRC32();
            crc.update(bytes,0,bytes.length-Integer.BYTES);
            crc.update(owner.getBytes(StandardCharsets.UTF_8));crc.update(0);
            crc.update(url.getBytes(StandardCharsets.UTF_8));crc.update(0);
            long date=start.toEpochDay();
            for(int i=0;i<Long.BYTES;i++){crc.update((int)date);date>>>=8;}
            return (int)crc.getValue();
        }
        static byte[] finish(ByteArrayOutputStream buf,Teachers.Week week)throws IOException{
            if(week.fingerprint==null || week.fingerprint.length()!=HASH || week.name==null
                    || week.url==null || week.start==null)return buf.toByteArray();
            DataOutputStream out=new DataOutputStream(buf);
            out.writeInt(VERSION);out.writeBytes(week.fingerprint);out.writeInt(0);
            byte[] bytes=buf.toByteArray();
            ByteBuffer.wrap(bytes).putInt(bytes.length-Integer.BYTES,checksum(bytes,week.name,week.url,week.start));
            return bytes;
        }
        static boolean present(byte[] bytes){
            return bytes!=null && bytes.length>SIZE && ByteBuffer.wrap(bytes).getInt(bytes.length-SIZE)==VERSION;
        }
        static String read(byte[] bytes,String owner,String url,java.time.LocalDate start){
            if(!present(bytes) || owner==null || start==null || url==null)return null;
            int expected=ByteBuffer.wrap(bytes).getInt(bytes.length-Integer.BYTES);
            if(expected!=checksum(bytes,owner,url,start))return null;
            return new String(bytes,bytes.length-SIZE+Integer.BYTES,HASH,StandardCharsets.US_ASCII);
        }
    }
    static final class Batch {
        final Map<String,Map<String,byte[]>> data=new LinkedHashMap<>();
        void put(String owner,String key,Object value)throws IOException{
            byte[] bytes=null;
            if(value!=null){
                ByteArrayOutputStream buf=new ByteArrayOutputStream();
                try(ObjectOutputStream out=new ObjectOutputStream(buf)){out.writeObject(value);}
                bytes=value instanceof Teachers.Week?WeekStamp.finish(buf,(Teachers.Week)value):buf.toByteArray();
            }
            raw(owner,key,bytes);
        }
        void raw(String owner,String key,byte[] bytes){
            data.computeIfAbsent(owner,k->new LinkedHashMap<>()).put(key,bytes);
        }
    }
    private void commit(Batch b)throws IOException{
        if(b.data.isEmpty())return;
        try{rows.write(b.data);}catch(RuntimeException e){throw new IOException("Ошибка записи расписания",e);}
    }
    static <T> T decode(byte[] bytes,Class<T> type)throws IOException{
        if(bytes==null)return null;
        try(ObjectInputStream in=new ObjectInputStream(new ByteArrayInputStream(bytes))){
            return type.cast(in.readObject());
        }catch(ClassNotFoundException|ClassCastException e){throw new IOException(e);}
    }
    // A malformed serialized value must not make unrelated weeks unreadable. Errors
    // from SQLite itself still propagate, so we never mistake an I/O failure for a missing record.
    private static <T> T record(byte[] bytes,Class<T> type){
        try{return decode(bytes,type);}
        catch(IOException|RuntimeException damaged){return null;}
    }
    private static <T> T legacy(File file,Class<T> type)throws IOException{
        try(ObjectInputStream in=new ObjectInputStream(new AtomicFile(file).openRead())){
            return type.cast(in.readObject());
        }catch(FileNotFoundException e){return null;}
        catch(ClassNotFoundException|ClassCastException|ObjectStreamException|EOFException e){
            // Preserve a damaged legacy file for recovery without blocking future syncs.
            File backup=new File(file.getPath()+".unreadable");
            if(backup.exists() || !file.renameTo(backup))throw new IOException(e);
            return null;
        }
    }
    File image(String hash){return new File(dir,"bells-"+hash+".img");}
    private boolean available(Bells.Image value){
        if(value==null || value.fingerprint==null)return false;
        File file=image(value.fingerprint);
        long length=file.length();
        return length>0 && (value.size==0 || length==value.size) && file.isFile();
    }
    private void loadBells(){
        if(!bellsLoaded){
            bells=record(rows.read("bells").get("current"),Bells.Image.class);
            bellsLoaded=true;
        }
        if(!available(bells))bells=null;
    }
    synchronized void failedImage(Bells.Image source){
        // Never invalidate a newer image saved while the decoder was working.
        if(source==bells)bells=null;
    }
    synchronized Bells.Image saveImage(Bells.Image value)throws IOException{
        loadBells();
        String hash=value.fingerprint!=null?value.fingerprint:ConditionalHttpCache.hash(value.bytes);
        File file=image(hash);
        if(bells==null || !hash.equals(bells.fingerprint)){
            if(value.bytes==null)throw new IOException("Отсутствует оригинал звонков");
            AtomicFile atomic=new AtomicFile(file);
            FileOutputStream out=atomic.startWrite();
            try{out.write(value.bytes);atomic.finishWrite(out);}
            catch(IOException e){atomic.failWrite(out);throw e;}
            if(file.length()!=value.bytes.length)throw new IOException("Не удалось сохранить оригинал звонков");
        }
        Bells.Image meta=new Bells.Image();
        meta.fingerprint=hash;meta.checked=value.checked;meta.title=value.title;meta.url=value.url;
        meta.size=(int)file.length();
        Batch b=new Batch();b.put("bells","current",meta);commit(b);
        Bells.Image previous=bells;bells=meta;
        if(previous!=null && !hash.equals(previous.fingerprint))image(previous.fingerprint).delete();
        return meta;
    }
    synchronized Repository.Snapshot group(String name)throws IOException{
        loadBells();
        Repository.Snapshot result=groups.get(name);
        if(result==null){
            byte[] status=rows.read("status/"+name).get("check");
            result=record(status,Repository.Snapshot.class);
            Map<String,byte[]> saved=rows.read("group/"+name);
            if(status==null && saved.isEmpty()){
                File file=Repository.scheduleFile(dir,name);
                result=legacy(file,Repository.Snapshot.class);
                if(result==null)result=new Repository.Snapshot();
                else {
                    if(result.bells!=null && result.bells.bytes!=null && (bells==null||result.bells.checked>bells.checked))
                        saveImage(result.bells);
                    result.bells=null;
                    saveGroup(name,result,true);
                    file.delete();
                }
            }else{
                if(result==null || result.weeks==null)result=new Repository.Snapshot();
                Batch repair=new Batch();
                for(Map.Entry<String,byte[]> entry:saved.entrySet()){
                    Timetable.Week week=record(entry.getValue(),Timetable.Week.class);
                    if(week==null || !entry.getKey().equals(week.url) || week.days==null || week.days.isEmpty()){
                        repair.put("group/"+name,entry.getKey(),null);
                    }else result.weeks.add(week);
                }
                if(!repair.data.isEmpty()){
                    result.checked=0;result.retryAt=0;result.weeksAttempted=0;
                    Repository.Snapshot meta=Repository.copy(result);
                    meta.weeks.clear();meta.bells=null;
                    repair.put("status/"+name,"check",meta);
                    // Cleanup is optional when storage is full. Valid weeks remain readable.
                    try{commit(repair);}catch(IOException ignored){}
                }
            }
            groups.put(name,result);
        }
        Repository.Snapshot snapshot=Repository.copy(result);
        snapshot.bells=bells;
        return snapshot;
    }
    synchronized void saveGroup(String name,Repository.Snapshot next,boolean status)throws IOException{
        Batch batch=new Batch();
        Repository.Snapshot old=groups.get(name);
        Map<String,Timetable.Week> existing=new HashMap<>();
        if(old!=null)for(Timetable.Week w:old.weeks)existing.put(w.url,w);
        // A slow refresh can outlive the four-entry group cache. Consult just
        // the stored keys so a moved week's previous URL is deleted too.
        else for(String url:rows.keys("group/"+name))existing.put(url,null);
        for(Timetable.Week w:next.weeks)if(existing.remove(w.url)!=w)batch.put("group/"+name,w.url,w);
        for(String url:existing.keySet())batch.put("group/"+name,url,null);
        if(status || old==null || old.weeks.isEmpty()){
            Repository.Snapshot meta=Repository.copy(next);
            meta.weeks.clear();meta.bells=null;
            batch.put("status/"+name,"check",meta);
        }
        commit(batch);
        groups.put(name,Repository.copy(next));
    }
    private static final class Visit implements Serializable {
        private static final long serialVersionUID=1L;
        long checked,retryAt,previewAt;
        int failures;
        String error,owner;
        Set<String> failed;
        // A failed first visit can be recorded without any offline weeks.
        // A subsequent successful save replaces this visit.
        transient boolean missing;
        Visit(long time,String problem){checked=time;error=problem;}
        // Most visits store just a timestamp and an owner. The first byte distinguishes
        // this representation from older Java streams and records carrying retry details.
        private static final byte SUCCESS_V1=1;
        private static final int HEADER=1+Long.BYTES,TRAILER=Integer.BYTES;
        private static int checksum(byte[] bytes){
            CRC32 crc=new CRC32();
            crc.update(bytes,0,bytes.length-TRAILER);
            return (int)crc.getValue();
        }
        void put(Batch batch,String section,String key)throws IOException{
            if((error!=null && !error.isEmpty()) || failed!=null || retryAt!=0 || failures!=0){
                batch.put(section,key,this);
                return;
            }
            byte[] name=owner==null?new byte[0]:owner.getBytes(StandardCharsets.UTF_8);
            ByteBuffer data=ByteBuffer.allocate(HEADER+name.length+TRAILER);
            data.put(SUCCESS_V1).putLong(checked).put(name);
            data.putInt(checksum(data.array()));
            batch.raw(section,key,data.array());
        }
        static Visit read(byte[] bytes){
            if(bytes==null || bytes.length==0)return null;
            if(bytes[0]!=SUCCESS_V1)return record(bytes,Visit.class);
            if(bytes.length<HEADER+TRAILER)return null;
            ByteBuffer data=ByteBuffer.wrap(bytes);
            if(data.getInt(bytes.length-TRAILER)!=checksum(bytes))return null;
            Visit visit=new Visit(data.getLong(1),null);
            int length=bytes.length-HEADER-TRAILER;
            if(length>0)visit.owner=new String(bytes,HEADER,length,StandardCharsets.UTF_8);
            return visit;
        }
    }
    private void writeSchedule(Batch b,String id,Teachers.Schedule old,Teachers.Schedule next)throws IOException{
        Map<String,Teachers.Week> existing=new HashMap<>();
        if(old!=null)for(Teachers.Week w:old.weeks)existing.put(w.url,w);
        if(next!=null)for(Teachers.Week w:next.weeks)if(existing.remove(w.url)!=w)b.put("teacher/"+id,w.url,w);
        for(String url:existing.keySet())b.put("teacher/"+id,url,null);
    }
    private void catalogue(Batch b,Teachers.State state)throws IOException{
        Teachers.State catalog=new Teachers.State();
        catalog.entries=state.entries;catalog.catalogueHashes=state.catalogueHashes;catalog.catalogueUrls=state.catalogueUrls;
        b.put("catalog","entries",catalog);
    }
    private boolean shared;
    private Teachers.State loadCatalogue()throws IOException{
        if(teachers!=null)return teachers;
        byte[] raw=rows.read("catalog").get("entries");
        Teachers.State state=record(raw,Teachers.State.class);
        File file=new File(dir,"teachers.bin");
        Teachers.State legacy=raw==null?legacy(file,Teachers.State.class):null;
        if(legacy!=null){
            state=legacy;
            Batch b=new Batch();
            if(state.catalogueHashes==null)state.catalogueHashes=new HashMap<>();
            if(state.catalogueUrls==null)state.catalogueUrls=new HashMap<>();
            catalogue(b,state);
            new Visit(state.checked,state.error).put(b,"catalogStatus","check");
            state.visited.addAll(state.schedules.keySet());
            for(String id:state.visited){
                Teachers.Entry entry=state.entries.get(id);
                Teachers.Schedule schedule=state.schedules.get(id);
                if(schedule!=null && entry!=null){
                    schedule.weeks.removeIf(w->!Teachers.sameName(entry.name,w.name));
                    if(schedule.weeks.isEmpty()){state.schedules.remove(id);schedule=null;}
                }
                writeSchedule(b,id,null,schedule);
                Visit visit=new Visit(schedule==null?0:schedule.checked,state.errors.get(id));
                visit.owner=entry==null?null:entry.name;
                visits.put(id,visit);visit.put(b,"visits",id);
            }
            commit(b);file.delete();
        }else{
            if(state==null)state=new Teachers.State();
            if(state.catalogueHashes==null)state.catalogueHashes=new HashMap<>();
            if(state.catalogueUrls==null)state.catalogueUrls=new HashMap<>();
            // Older caches did not store the relation between publication dates and
            // catalogue URLs. Only an intact mapping can justify skipping the HTML.
            if(!state.catalogueUrls.isEmpty()){
                Set<java.time.LocalDate> covered=new HashSet<>();
                for(Teachers.Entry entry:state.entries.values())covered.addAll(entry.urls.keySet());
                if(!covered.equals(state.catalogueUrls.keySet()))state.catalogueUrls.clear();
            }
            Visit status=Visit.read(rows.read("catalogStatus").get("check"));
            if(status!=null && !state.entries.isEmpty()){
                state.checked=status.checked;state.error=status.error==null?"":status.error;
            }
            for(Map.Entry<String,byte[]> row:rows.read("visits").entrySet()){
                Visit v=Visit.read(row.getValue());
                if(v==null)v=new Visit(0,null);
                state.visited.add(row.getKey());visits.put(row.getKey(),v);
                if(v.error!=null)state.errors.put(row.getKey(),v.error);
            }
        }
        teachers=state;
        return state;
    }
    /** Only callers holding this monitor may use this reference. Never expose it to callbacks. */
    Teachers.State forUpdate(String id)throws IOException{
        return forUpdate(id,null);
    }
    Teachers.State forUpdate(String id,Map<String,String> fingerprints)throws IOException{
        if(!Thread.holdsLock(this))throw new IllegalStateException("store lock required");
        // Opening a teacher during a burst must see their completed request
        // immediately, even before the next progress notification.
        PendingChecks ready=id==null?null:pendingVisits.get(id);
        if(ready!=null)ready.flush();
        Teachers.State state=loadCatalogue();
        if(id==null || !state.visited.contains(id) || state.schedules.containsKey(id))return state;
        Teachers.Entry entry=state.entries.get(id);
        Visit visit=visits.get(id);
        if(entry==null || visit!=null && visit.missing)return state;
        Map<String,byte[]> saved=rows.read("teacher/"+id);
        if(fingerprints!=null && visit!=null && visit.checked>0 && visit.failed==null && visit.error==null
                && saved.size()==entry.urls.size() && entry.name.equals(visit.owner)){
            for(Map.Entry<java.time.LocalDate,String> page:entry.urls.entrySet()){
                String url=page.getValue();
                String hash=WeekStamp.read(saved.get(url),entry.name,url,page.getKey());
                if(hash==null)break;
                fingerprints.put(url,hash);
            }
            if(!fingerprints.isEmpty() && fingerprints.size()==saved.size())return state;
            fingerprints.clear();
        }
        Teachers.Schedule schedule=new Teachers.Schedule();
        Batch repair=null;
        for(Map.Entry<String,byte[]> row:saved.entrySet()){
            Teachers.Week week=record(row.getValue(),Teachers.Week.class);
            if(week==null || !row.getKey().equals(week.url) || week.days==null || week.days.isEmpty()
                    || WeekStamp.present(row.getValue()) && WeekStamp.read(row.getValue(),week.name,week.url,week.start)==null
                    || !Teachers.sameName(entry.name,week.name)){
                if(repair==null)repair=new Batch();
                repair.put("teacher/"+id,row.getKey(),null);
                continue;
            }
            schedule.weeks.add(week);
        }
        if(repair!=null){
            // A retired URL will never be overwritten by a future refresh. Remove
            // the unreadable row and expire this visit in the same transaction.
            if(visit!=null){visit.checked=0;visit.put(repair,"visits",id);}
            try{commit(repair);}catch(IOException ignored){}
        }
        if(schedule.weeks.isEmpty()){
            if(visit!=null)visit.missing=true;
            return state;
        }
        if(visit!=null){
            schedule.checked=visit.checked;
            if(visit.failed!=null)schedule.retryUrls.addAll(visit.failed);
        }
        writable().schedules.put(id,schedule);
        return teachers;
    }
    synchronized Teachers.State teacher(String id)throws IOException{
        Teachers.State result=forUpdate(id);
        shared=true;
        return result;
    }
    // Copy the maps once after a reader has received a snapshot, not once per checked teacher.
    // Individual entries, weeks and schedules are immutable after publication.
    private Teachers.State writable(){
        if(shared){teachers=edit(teachers);shared=false;}
        else teachers.revision=Math.max(System.currentTimeMillis(),teachers.revision+1);
        return teachers;
    }
    static Teachers.State edit(Teachers.State old){
        Teachers.State next=new Teachers.State();
        next.checked=old.checked;next.revision=Math.max(System.currentTimeMillis(),old.revision+1);
        next.entries=old.entries;next.catalogueHashes=old.catalogueHashes;next.catalogueUrls=old.catalogueUrls;next.error=old.error;
        next.schedules.putAll(old.schedules);next.errors.putAll(old.errors);next.visited.addAll(old.visited);
        return next;
    }
    synchronized void saveCatalogue(Teachers.State state)throws IOException{
        Batch b=new Batch();
        if(state.entries!=teachers.entries || !state.catalogueHashes.equals(teachers.catalogueHashes)
                || !state.catalogueUrls.equals(teachers.catalogueUrls))catalogue(b,state);
        new Visit(state.checked,state.error).put(b,"catalogStatus","check");
        // cpNN.htm is an address inside one publication, not a permanent person identifier.
        // Invalidate the previous visit and its data atomically with a confirmed reassignment.
        Set<String> reassigned=new HashSet<>();
        if(state.entries!=teachers.entries)for(String id:state.visited){
            Teachers.Entry before=teachers.entries.get(id),after=state.entries.get(id);
            if(after==null)continue;
            Visit saved=visits.get(id);
            String owner=before!=null?before.name:saved==null?null:saved.owner;
            Teachers.Schedule old=state.schedules.get(id);
            if(owner==null && old!=null && !old.weeks.isEmpty())owner=old.weeks.get(0).name;
            if(owner!=null && !Teachers.sameName(owner,after.name)){
                reassigned.add(id);
                for(String url:rows.keys("teacher/"+id))b.put("teacher/"+id,url,null);
                b.put("visits",id,null);
            }
        }
        commit(b);
        for(String id:reassigned){
            state.schedules.remove(id);state.errors.remove(id);state.visited.remove(id);visits.remove(id);
        }
        teachers=state;shared=false;
    }
    synchronized boolean coolingDown(String id,long now){
        Visit visit=visits.get(id);
        return visit!=null && visit.retryAt>now && visit.retryAt-now<=Repository.MAX_RETRY;
    }
    synchronized boolean resumePreview(String id,long now){
        Visit visit=visits.get(id);
        return visit!=null && Repository.fresh(visit.previewAt,now);
    }
    // Keep the original references until flush. A newer visit or a reassigned
    // catalogue entry must win even if it finishes before this batch is committed.
    static final class Check {
        final Teachers.Entry entry;
        final Teachers.Schedule previous,updated;
        final Visit visit;
        final boolean writesWeeks;
        Check(Teachers.Entry entry,long time){
            this.entry=entry;previous=null;updated=null;writesWeeks=false;
            visit=new Visit(time,null);visit.owner=entry.name;
        }
        Check(Teachers.Entry entry,Teachers.Schedule previous,Teachers.Schedule updated){
            this.entry=entry;this.previous=previous;this.updated=updated;
            writesWeeks=previous==null || !previous.weeks.equals(updated.weeks);
            visit=new Visit(updated.checked,null);visit.owner=entry.name;
        }
    }
    // One instance per refresh. Workers enqueue under the store monitor.
    // Limit the number of schedules held for a transaction, but allow a run
    // consisting only of timestamps to finish in a single transaction.
    final class PendingChecks {
        private final List<Check> items=new ArrayList<>();
        private boolean closed;
        private int payloads;
        final List<String> failures=new ArrayList<>();
        int unsavedChanges;
        void add(Check check)throws InterruptedIOException{
            if(!Thread.holdsLock(ScheduleStore.this))throw new IllegalStateException("store lock required");
            if(closed || Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            items.add(check);
            if(check.updated!=null && check.updated.lastChanged)unsavedChanges++;
            pendingVisits.put(check.entry.id,this);
            if(check.writesWeeks && ++payloads>=16)flush();
        }
        private void detach(){
            for(Check check:items)pendingVisits.remove(check.entry.id,this);
        }
        void flush(){
            synchronized(ScheduleStore.this){
                if(items.isEmpty())return;
                detach();
                // Saves may also skip a stale result after a newer manual visit.
                try{unsavedChanges-=saveChecks(items);}
                catch(IOException e){
                    for(Check check:items)failures.add(check.entry.id);
                }
                items.clear();payloads=0;
            }
        }
        void close(){
            synchronized(ScheduleStore.this){
                closed=true;detach();items.clear();
            }
        }
    }
    synchronized int saveChecks(List<Check> checks)throws IOException{
        checks.removeIf(check->teachers.entries.get(check.entry.id)!=check.entry
            || teachers.schedules.get(check.entry.id)!=check.previous || teachers.errors.containsKey(check.entry.id));
        if(checks.isEmpty())return 0;
        Batch batch=new Batch();
        for(Check check:checks){
            if(check.writesWeeks)writeSchedule(batch,check.entry.id,check.previous,check.updated);
            check.visit.put(batch,"visits",check.entry.id);
        }
        commit(batch);
        Teachers.State state=null;
        int changed=0;
        for(Check check:checks){
            visits.put(check.entry.id,check.visit);
            if(check.updated==null)continue;
            if(state==null)state=writable();
            state.schedules.put(check.entry.id,check.updated);
            if(check.updated.lastChanged)changed++;
        }
        return changed;
    }
    synchronized void saveTeacher(String id,Teachers.Schedule next,String error)throws IOException{
        Batch b=new Batch();
        Teachers.Schedule old=teachers.schedules.get(id);
        if(next!=old)writeSchedule(b,id,old,next);
        Visit visit=new Visit(next==null?0:next.checked,error);
        visit.missing=next==null;
        visit.owner=teachers.entries.get(id).name;
        if(next!=null && next.retryUrls!=null && !next.retryUrls.isEmpty()){
            visit.failed=next.retryUrls;
            if(error==null)visit.previewAt=System.currentTimeMillis();
        }
        if(error!=null){
            Visit previous=visits.get(id);
            visit.failures=previous==null?1:Math.min(8,previous.failures+1);
            visit.retryAt=System.currentTimeMillis()+Repository.retryDelay(visit.failures);
        }
        visit.put(b,"visits",id);
        commit(b);
        visits.put(id,visit);
        Teachers.State state=writable();
        state.visited.add(id);
        if(error==null)state.errors.remove(id);else state.errors.put(id,error);
        if(next!=null)state.schedules.put(id,next);
    }

    /** Invoked by the user. Retain the newest offline week even for an inactive group. */
    private LocalDate historyMonday;

    // Run on the serial refresh worker so an in-flight snapshot cannot restore deleted weeks.
    synchronized boolean pruneHistory(LocalDate today)throws IOException{
        LocalDate monday=today.with(java.time.DayOfWeek.MONDAY);
        if(historyMonday==null)historyMonday=record(rows.read("maintenance").get("history"),LocalDate.class);
        if(monday.equals(historyMonday))return false;
        LocalDate cutoff=monday.minusWeeks(8);
        Batch batch=new Batch();
        Set<String> changed=new HashSet<>();
        for(String owner:rows.owners("group/")){
            Map<String,byte[]> saved=rows.read(owner);
            if(saved.size()<2)continue;
            Map<String,LocalDate> ends=new HashMap<>();
            LocalDate latest=LocalDate.MIN;
            for(Map.Entry<String,byte[]> entry:saved.entrySet()){
                Timetable.Week week=record(entry.getValue(),Timetable.Week.class);
                if(week==null || !entry.getKey().equals(week.url) || week.days==null || week.days.isEmpty())continue;
                LocalDate end=week.days.lastKey();
                ends.put(entry.getKey(),end);
                if(end.isAfter(latest))latest=end;
            }
            for(Map.Entry<String,LocalDate> entry:ends.entrySet()){
                LocalDate end=entry.getValue();
                if(end.isBefore(cutoff) && end.isBefore(latest)){
                    batch.raw(owner,entry.getKey(),null);
                    changed.add(owner.substring("group/".length()));
                }
            }
        }
        // A failed transaction must leave both the old weeks and the retry opportunity intact.
        batch.put("maintenance","history",monday);
        commit(batch);
        historyMonday=monday;
        for(String name:changed)groups.remove(name);
        return !changed.isEmpty();
    }
}
