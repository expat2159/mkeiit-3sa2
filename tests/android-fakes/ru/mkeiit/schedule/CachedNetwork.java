package ru.mkeiit.schedule;
import android.content.Context;
import java.io.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
public final class CachedNetwork {
 public interface Server{ConditionalHttpCache.Response get(String url)throws IOException;}
 public static Server server;
 public static final java.util.concurrent.atomic.AtomicInteger catalogueReads=new java.util.concurrent.atomic.AtomicInteger();
 public static final java.util.concurrent.atomic.AtomicInteger catalogueParses=new java.util.concurrent.atomic.AtomicInteger();
 private static ConditionalHttpCache cache;
 public static void reset(File dir,Server source){server=source;cache=new ConditionalHttpCache(dir,(url,headers,limit)->server.get(url));}
 public static ConditionalHttpCache.Resource fetch(Context context,String url,int limit,String known)throws IOException{
  ConditionalHttpCache.Resource page=cache.get(url,limit,known);
  if(url.endsWith("/cp.htm") && !page.downloaded && page.bytes!=null)catalogueReads.incrementAndGet();
  return page;
 }
 public static ConditionalHttpCache.Resource fetch(Context context,String url,int limit)throws IOException{return fetch(context,url,limit,null);}
 public static Document document(Context context,String url)throws IOException{return document(fetch(context,url,3*1024*1024),url);}
 public static Document document(ConditionalHttpCache.Resource resource,String url)throws IOException{
  if(url.endsWith("/cp.htm"))catalogueParses.incrementAndGet();
  return Jsoup.parse(new ByteArrayInputStream(resource.bytes),"UTF-8",url);
 }
}
