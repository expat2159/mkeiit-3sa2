package ru.mkeiit.schedule;

import android.content.Context;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

public final class CachedNetwork {
    private static final int TIMEOUT_MS=25000;
    private static final java.util.regex.Pattern CHARSET=java.util.regex.Pattern.compile("(?i)charset\\s*=\\s*[\"']?([^\\s;\"']+)");
    private static ConditionalHttpCache cache;
    static synchronized ConditionalHttpCache cache(Context context){
        if(cache==null){
            File directory=new File(context.getCacheDir(),"http-resources");
            File legacy=new File(context.getFilesDir(),"http-resources");
            // Move once without copying bodies. Never overwrite a newer cache.
            if(legacy.isDirectory() && (directory.exists() || !legacy.renameTo(directory))){
                try{
                    ConditionalHttpCache.deleteFiles(legacy);
                    if(!legacy.delete() && legacy.exists())android.util.Log.w("CachedNetwork","Old cache directory remains");
                }catch(IOException e){android.util.Log.w("CachedNetwork","Old cache cleanup failed",e);}
            }
            cache=new ConditionalHttpCache(directory,CachedNetwork::request);
        }
        return cache;
    }
    static long configure(HttpURLConnection response,String agent,int timeout){
        response.setInstanceFollowRedirects(false);
        response.setUseCaches(false);
        response.setConnectTimeout(timeout);response.setReadTimeout(timeout/2);
        response.setRequestProperty("User-Agent",agent);
        // Explicit negotiation disables Android's transparent decompression.
        // A 304 can describe the compressed original, but has no body to decode.
        response.setRequestProperty("Accept-Encoding","gzip");
        return System.nanoTime()+timeout*1000000L;
    }
    private static ConditionalHttpCache.Response request(String url,java.util.Map<String,String> headers,int limit)throws IOException{
        // Threads waiting on another caller for this URL must not occupy a network slot.
        try{Workers.network.acquire();}catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        HttpURLConnection response=null;
        try{
            response=(HttpURLConnection)URI.create(url).toURL().openConnection();
            long deadline=configure(response,"MKEIIT-3SA2/1.35 (Android)",TIMEOUT_MS);
            headers.forEach(response::setRequestProperty);
            int status=response.getResponseCode();
            if(status<200 || status>=400)throw new org.jsoup.HttpStatusException("Ошибка сайта",status,url);
            ConditionalHttpCache.Response result=new ConditionalHttpCache.Response(status,null);
            if(status!=200 && status!=304)return result;
            try(InputStream input=response.getInputStream()){
                if(status==200)result.body=readBody(input,response,limit,deadline);
            }
            result.etag=response.getHeaderField("ETag");result.lastModified=response.getHeaderField("Last-Modified");
            result.date=response.getHeaderField("Date");String type=response.getHeaderField("Content-Type");
            if(type!=null){java.util.regex.Matcher charset=CHARSET.matcher(type);if(charset.find())result.charset=charset.group(1);}
            // Closing the completed stream allows the next URL to reuse the TLS connection.
            response=null;
            return result;
        }finally{
            try{if(response!=null)response.disconnect();}
            finally{Workers.network.release();}
        }
    }
    // Read timeouts alone do not bound a continuous stream of small chunks.
    private static int fill(InputStream in,byte[] block,long deadline)throws IOException{
        int offset=0;
        while(offset<block.length){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            if(System.nanoTime()-deadline>=0)throw new java.net.SocketTimeoutException();
            int count=in.read(block,offset,block.length-offset);
            if(count<0)break;
            offset+=count;
        }
        return offset;
    }
    static byte[] readBody(InputStream in,HttpURLConnection response,int limit,long deadline)throws IOException{
        String encoding=response.getHeaderField("Content-Encoding");
        if("gzip".equalsIgnoreCase(encoding)){
            try(InputStream decoded=new GZIPInputStream(in,8192)){return collect(decoded,limit,deadline);}
        }
        if("deflate".equalsIgnoreCase(encoding)){
            // Both the zlib-wrapped HTTP format and legacy raw DEFLATE occur in practice.
            PushbackInputStream input=new PushbackInputStream(in,2);
            int a=input.read(),b=input.read();
            if(b<0)throw new EOFException("Загрузка прервалась");
            input.unread(b);input.unread(a);
            boolean wrapped=(a&15)==8 && a<128 && (a*256+b)%31==0;
            Inflater inflater=new Inflater(!wrapped);
            try(InputStream decoded=new InflaterInputStream(input,inflater,8192)){return collect(decoded,limit,deadline);}
            finally{inflater.end();}
        }
        if(encoding!=null && !encoding.equalsIgnoreCase("identity"))throw new IOException("Неизвестный формат сжатия");
        String length=response.getHeaderField("Content-Length");
        if(length!=null && response.getHeaderField("Transfer-Encoding")==null){
            int size;
            try{size=Integer.parseInt(length.trim());}
            catch(NumberFormatException e){throw new IOException("Некорректный размер ответа",e);}
            if(size<0 || size>limit)throw new IOException("Некорректный размер ответа");
            byte[] body=new byte[size];
            if(fill(in,body,deadline)!=size)throw new EOFException("Загрузка прервалась");
            if(in.read()!=-1)throw new IOException("Ответ длиннее указанного размера");
            return body;
        }
        return collect(in,limit,deadline);
    }
    private static byte[] collect(InputStream in,int limit,long deadline)throws IOException{
        // For compressed and chunked responses the decoded size is unknown. Collect
        // bounded chunks and copy them only once when the final length is known.
        java.util.List<byte[]> blocks=new java.util.ArrayList<>();
        int total=0;
        while(total<limit){
            byte[] block=new byte[Math.min(16384,limit-total)];
            int count=fill(in,block,deadline);
            if(count>0){blocks.add(block);total+=count;}
            if(count<block.length)break;
        }
        if(total==limit && in.read()!=-1)throw new IOException("Ответ сайта слишком большой");
        if(blocks.size()==1 && blocks.get(0).length==total)return blocks.get(0);
        byte[] body=new byte[total];
        int offset=0;
        for(byte[] block:blocks){
            int count=Math.min(block.length,total-offset);
            System.arraycopy(block,0,body,offset,count);
            offset+=count;
        }
        return body;
    }
    public static ConditionalHttpCache.Resource fetch(Context context,String url,int limit)throws IOException{
        return fetch(context,url,limit,null);
    }
    static ConditionalHttpCache.Resource fetch(Context context,String url,int limit,String known)throws IOException{
        if(!Timetable.trusted(url))throw new IOException("Недопустимый адрес расписания");
        return cache(context).get(url,limit,known);
    }
    public static Document document(ConditionalHttpCache.Resource resource,String url)throws IOException{
        if(resource.bytes==null)throw new IOException("Отсутствует содержимое страницы");
        return Jsoup.parse(new ByteArrayInputStream(resource.bytes),resource.charset,url);
    }
    public static Document document(Context context,String url)throws IOException{return document(fetch(context,url,3*1024*1024),url);}
}
