package ru.mkeiit.schedule;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.time.format.*;
import java.util.*;

/** Per-URL conditional requests. 304 reuses a matching parsed model or a verified local body. */
public final class ConditionalHttpCache {
    public interface Transport {Response get(String url,Map<String,String> headers,int maxBytes)throws IOException;}
    public static final class Response {
        public int status;
        public byte[] body;
        public String etag,lastModified,date,charset;
        public Response(int status,byte[] body){this.status=status;this.body=body;}
    }
    interface Parser<T> {T parse(Resource resource)throws IOException;}
    public final class Resource {
        private final String url;
        public final byte[] bytes;
        public final String fingerprint,charset;
        public final boolean downloaded,changed;
        Resource(Record record,byte[] body,boolean downloaded,boolean changed){
            url=record.url;bytes=body;fingerprint=record.hash;charset=record.charset;this.downloaded=downloaded;this.changed=changed;
        }
        // A syntactically complete HTTP response can still be an interrupted
        // timetable. Do not send its validators again if the parser rejected it.
        <T> T parse(Parser<T> parser)throws IOException{
            try{return parser.parse(this);}
            catch(IOException|IllegalArgumentException|DateTimeException e){reject();throw e;}
        }
        void reject(){
            if(bytes!=null)discard(url,fingerprint);
        }
    }
    private static final class Record implements Serializable {
        private static final long serialVersionUID=1L;
        String url,hash,etag,modifiedSince,charset;
        transient File file;
        transient long modified,length;
        int size;
    }
    // Keep only small metadata in memory, never HTML or image buffers. A hit still
    // verifies that the metadata and the companion file have not disappeared.
    private final Map<String,Record> recent=Collections.synchronizedMap(new LinkedHashMap<String,Record>(32,.75f,true){
        private static final long serialVersionUID=1L;
        protected boolean removeEldestEntry(Map.Entry<String,Record> entry){return size()>256;}
    });
    private volatile long generation;
    private final File directory;
    private final Transport transport;
    private final long maxStorage;
    public ConditionalHttpCache(File directory,Transport transport){this(directory,transport,64L*1024*1024);}
    public ConditionalHttpCache(File directory,Transport transport,long maxStorage){this.directory=directory;this.transport=transport;this.maxStorage=maxStorage;}
    private final KeyedLocks locks=new KeyedLocks();
    public Resource get(String url,int maxBytes)throws IOException{
        return get(url,maxBytes,null);
    }
    // A caller with an exact offline model can skip reading the cached HTML on 304.
    Resource get(String url,int maxBytes,String known)throws IOException{
        long start=generation;
        try(KeyedLocks.Guard ignored=locks.acquire(url)){
            return getLocked(url,maxBytes,known,start);
        }
    }
    private Resource getLocked(String url,int maxBytes,String known,long start)throws IOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        Record old=read(url,maxBytes);Map<String,String> headers=new LinkedHashMap<>();
        if(old!=null){if(old.etag!=null)headers.put("If-None-Match",old.etag);if(old.modifiedSince!=null)headers.put("If-Modified-Since",old.modifiedSince);}
        Response response=transport.get(url,headers,maxBytes);
        if(response.status==304){
            if(old!=null){
                if(old.hash.equals(known))return new Resource(old,null,false,false);
                byte[] cached=loadBody(old);
                if(cached!=null)return new Resource(old,cached,false,false);
            }
            // A missing/corrupt body must never be considered an unchanged resource.
            response=transport.get(url,Collections.emptyMap(),maxBytes);
        }
        if(response.status!=200)throw new IOException("Ошибка сайта: HTTP "+response.status);
        if(response.body==null || response.body.length>maxBytes)throw new IOException("Некорректный размер ответа сайта");
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        Record record=new Record();record.url=url;record.hash=hash(response.body);record.etag=nonempty(response.etag);record.charset=nonempty(response.charset);
        record.modifiedSince=nonempty(response.lastModified);
        if(record.modifiedSince==null)record.modifiedSince=conservativeSince(response.date);
        record.size=response.body.length;
        // A 200 already supplied verified bytes. A caller with the same model never
        // needs a second copy, and a later cold 304 still validates the on-disk body.
        boolean same=old!=null && record.hash.equals(old.hash) && record.size==old.size
            && (record.hash.equals(known) || matchesBody(old,response.body));
        if(!same || !Objects.equals(record.etag,old.etag) || !Objects.equals(record.charset,old.charset)
                || !Objects.equals(record.modifiedSince,old.modifiedSince)){
            // Offline schedules live in separate storage. Failure of this optional
            // cache should not discard a valid response before it can be parsed.
            try{save(record,response.body,same,start);}
            catch(IOException e){
                synchronized(this){size=-1;recent.remove(url);}
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            }
        }
        return new Resource(record,response.body,true,old==null || !record.hash.equals(old.hash));
    }
    private static final DateTimeFormatter HTTP_DATE=DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'",Locale.US).withZone(ZoneOffset.UTC);
    /** Some static HTML omits Last-Modified but honors IMS. Use the server's own clock, with a safety margin. */
    static String conservativeSince(String serverDate){
        if(serverDate==null)return null;
        try{
            Instant time=ZonedDateTime.parse(serverDate,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().minusSeconds(2);
            return HTTP_DATE.format(time);
        }catch(DateTimeException e){return null;}
    }
    private static String nonempty(String value){return value==null || value.trim().isEmpty()?null:value;}
    private File file(String url)throws IOException{return new File(directory,hash(url.getBytes(java.nio.charset.StandardCharsets.UTF_8))+".http");}
    private void remember(Record record,File target){
        record.file=target;
        record.modified=target.lastModified();
        record.length=target.length();
        if(record.length>0 && record.length<=4096)recent.put(record.url,record);
        else recent.remove(record.url);
    }
    private Record read(String url,int limit){
        try{
            Record record=recent.get(url);
            File target=record==null?file(url):record.file;
            if(record==null || record.modified!=target.lastModified() || record.length!=target.length()){
                recent.remove(url);
                try(ObjectInputStream input=new ObjectInputStream(new FileInputStream(target))){
                    record=(Record)input.readObject();
                }
                if(!url.equals(record.url) || record.hash==null || record.size<=0)return null;
                remember(record,target);
            }
            if(record.size>limit || bodyFile(target).length()!=record.size)return null;
            long now=System.currentTimeMillis();
            if(now-record.modified>3600000 && target.setLastModified(now))record.modified=target.lastModified();
            return record;
        }catch(Exception e){return null;}
    }
    private static File bodyFile(File meta){return new File(meta.getPath()+".body");}
    private boolean matchesBody(Record record,byte[] body){
        try(InputStream input=new FileInputStream(bodyFile(record.file))){
            byte[] chunk=new byte[Math.min(16384,record.size)];
            int offset=0;
            while(offset<record.size){
                int n=input.read(chunk,0,Math.min(chunk.length,record.size-offset));
                if(n<=0)return false;
                for(int i=0;i<n;i++)if(chunk[i]!=body[offset+i])return false;
                offset+=n;
            }
            return input.read()==-1;
        }catch(IOException e){return false;}
    }
    private byte[] loadBody(Record record){
        try(DataInputStream input=new DataInputStream(new FileInputStream(bodyFile(record.file)))){
            byte[] data=new byte[record.size];
            input.readFully(data);
            return input.read()==-1 && hash(data).equals(record.hash)?data:null;
        }catch(IOException e){return null;}
    }
    private long size=-1;
    private void save(Record record,byte[] body,boolean reuse,long start)throws IOException{
        if(body.length==0 || body.length>maxStorage)return;
        File target=file(record.url);
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        try(ObjectOutputStream output=new ObjectOutputStream(buf)){output.writeObject(record);}
        synchronized(this){
            if(start!=generation || (long)buf.size()+body.length>maxStorage)return;
            if(!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())throw new IOException("Не удалось создать кэш проверки изменений");
            long before=target.length()+bodyFile(target).length();
            if(!reuse || bodyFile(target).length()!=record.size)replace(bodyFile(target),body);
            replace(target,buf.toByteArray());
            remember(record,target);
            if(size>=0)size+=target.length()+bodyFile(target).length()-before;
            if(size<0 || size>maxStorage)prune(target);
        }
    }
    private void replace(File target,byte[] data)throws IOException{
        File temporary=File.createTempFile("resource-",".tmp",directory);
        try{
            Files.write(temporary.toPath(),data);
            try{Files.move(temporary.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
            catch(AtomicMoveNotSupportedException e){Files.move(temporary.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING);}
        }finally{temporary.delete();}
    }
    private void prune(File protectedFile){
        File[] all=directory.listFiles();if(all==null)return;
        List<File> files=new ArrayList<>();
        size=0;
        for(File f:all){
            String name=f.getName();
            if(name.endsWith(".http")){
                File body=bodyFile(f);
                if(body.length()==0){f.delete();body.delete();continue;}
                size+=f.length()+body.length();files.add(f);
            }else if(name.endsWith(".http.body")){
                if(!new File(directory,name.substring(0,name.length()-5)).isFile())f.delete();
            }else if(name.startsWith("resource-") && name.endsWith(".tmp"))f.delete();
        }
        if(size<=maxStorage)return;
        // Read each timestamp once. Calling lastModified in every comparison can
        // turn a single eviction pass into thousands of extra filesystem queries.
        Map<File,Long> modified=new HashMap<>();
        for(File f:files)modified.put(f,f.lastModified());
        files.sort(Comparator.comparingLong(modified::get));
        for(File f:files){
            if(size<=maxStorage*3/4)break;
            if(f.equals(protectedFile))continue;
            for(File part:new File[]{f,bodyFile(f)}){long length=part.length();if(part.delete())size-=length;}
        }
    }
    private synchronized void discard(String url,String fingerprint){
        Record record=read(url,Integer.MAX_VALUE);
        // Parsing is outside the URL lock. A newer response may already be on disk.
        if(record==null || !fingerprint.equals(record.hash))return;
        recent.remove(url);
        for(File part:new File[]{record.file,bodyFile(record.file)}){
            long length=part.length();
            if(part.delete() && size>=0)size-=length;
        }
    }
    synchronized void clear()throws IOException{
        generation++;
        recent.clear();
        size=-1;
        deleteFiles(directory);
    }
    static void deleteFiles(File directory)throws IOException{
        File[] files=directory.listFiles();
        boolean failed=files==null && directory.exists();
        if(files!=null)for(File f:files)if(f.getName().endsWith(".http")||f.getName().endsWith(".body")
            || f.getName().startsWith("resource-") && f.getName().endsWith(".tmp")){
            if(!f.delete() && f.exists())failed=true;
        }
        if(failed)throw new IOException("Не удалось удалить временные файлы");
    }
    private static final String HEX="0123456789abcdef";
    public static String hash(byte[] bytes)throws IOException{
        try{byte[] digest=MessageDigest.getInstance("SHA-256").digest(bytes);StringBuilder result=new StringBuilder(64);for(byte b:digest)result.append(HEX.charAt((b&255)>>>4)).append(HEX.charAt(b&15));return result.toString();}
        catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}
    }
}
