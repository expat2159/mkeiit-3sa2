package ru.mkeiit.schedule;

import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import org.junit.Test;
import static org.junit.Assert.*;

/** Exercise the real HTTP transport on loopback, including a premature end of the stream. */
public class HttpTransportTest {
    static ConditionalHttpCache.Response exchange(String headers,byte[] body,int limit)throws Exception{
        return exchange(headers,body,limit,Collections.emptyMap());
    }
    private static ConditionalHttpCache.Response exchange(String headers,byte[] body,int limit,Map<String,String> conditions)throws Exception{
        Method request=CachedNetwork.class.getDeclaredMethod("request",String.class,Map.class,int.class);
        request.setAccessible(true);
        try(ServerSocket server=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){
            server.setSoTimeout(10000);
            FutureTask<Void> sender=new FutureTask<>(()->{
                try(Socket peer=server.accept()){
                    peer.setSoTimeout(10000);
                    BufferedReader in=new BufferedReader(new InputStreamReader(peer.getInputStream(),StandardCharsets.US_ASCII));
                    Map<String,String> received=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                    for(String line;(line=in.readLine())!=null && !line.isEmpty();){
                        int sep=line.indexOf(':');
                        if(sep>0)received.put(line.substring(0,sep),line.substring(sep+1).trim());
                    }
                    for(Map.Entry<String,String> entry:conditions.entrySet())assertEquals(entry.getValue(),received.get(entry.getKey()));
                    OutputStream out=peer.getOutputStream();
                    out.write(("HTTP/1.1 "+headers+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    try{out.write(body);}catch(SocketException ignored){/* A rejected body can be closed early. */}
                }
                return null;
            });
            Thread mock=new Thread(sender,"test-http");mock.setDaemon(true);mock.start();
            try{
                return (ConditionalHttpCache.Response)request.invoke(null,"http://127.0.0.1:"+server.getLocalPort()+"/",
                    conditions,limit);
            }catch(InvocationTargetException e){
                if(e.getCause() instanceof Exception)throw (Exception)e.getCause();
                throw e;
            }finally{sender.get(15,TimeUnit.SECONDS);}
        }
    }
    private static byte[] gzip(byte[] bytes)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(GZIPOutputStream stream=new GZIPOutputStream(out)){stream.write(bytes);}
        return out.toByteArray();
    }
    private static String gzipped(int length){
        return "200 OK\r\nContent-Encoding: gzip\r\nContent-Length: "+length;
    }
    @Test public void brokenCompressedStreamIsARecoverableNetworkError()throws Exception{
        byte[] valid=gzip(new byte[2048]);
        byte[] partial=Arrays.copyOf(valid,valid.length-4);
        assertThrows(IOException.class,()->exchange(gzipped(partial.length),partial,4096));
    }
    @Test public void notModifiedNeedsNoDecoderEvenWhenGzipAndSizeAreAdvertised()throws Exception{
        Map<String,String> validators=new HashMap<>();
        validators.put("If-None-Match","\"old\"");
        validators.put("If-Modified-Since","Tue, 15 Nov 1994 08:12:31 GMT");
        for(String length:new String[]{"","\r\nContent-Length: 63042"}){
            ConditionalHttpCache.Response r=exchange("304 Not Modified\r\nContent-Encoding: gzip"+length,
                new byte[0],8,validators);
            assertEquals(304,r.status);assertNull(r.body);
        }
    }
    @Test public void compressedPayloadsAreDecodedOrRejectedBeforeCaching()throws Exception{
        byte[] plain="Расписание преподавателя".getBytes(StandardCharsets.UTF_8);
        for(boolean raw:new boolean[]{false,true}){
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            Deflater compressor=new Deflater(6,raw);
            try(DeflaterOutputStream out=new DeflaterOutputStream(data,compressor)){out.write(plain);}
            finally{compressor.end();}
            String header="200 OK\r\nContent-Encoding: deflate\r\nContent-Length: "+data.size();
            assertArrayEquals(plain,exchange(header,data.toByteArray(),plain.length).body);
            assertThrows(IOException.class,()->exchange(header,data.toByteArray(),plain.length-1));
        }
        assertThrows(IOException.class,()->exchange("200 OK\r\nContent-Encoding: unsupported",plain,4096));
    }
    @Test public void shortFixedLengthBodyIsRejected()throws Exception{
        assertThrows(IOException.class,()->exchange("200 OK\r\nContent-Length: 4096",new byte[2000],4096));
    }
    @Test public void limitsApplyToDecodedBytes()throws Exception{
        byte[] original=new byte[32768];Arrays.fill(original,(byte)45);
        byte[] zipped=gzip(original);
        assertArrayEquals(original,exchange(gzipped(zipped.length),zipped,original.length).body);
        assertThrows(IOException.class,()->exchange(gzipped(zipped.length),zipped,original.length-1));
        assertThrows(IOException.class,()->exchange("200 OK\r\nContent-Length: 32768",original,original.length-1));
        assertThrows(IOException.class,()->exchange("200 OK",original,original.length-1));
    }
    @Test public void chunkedResponsesAndServerErrorsReleaseNetworkSlots()throws Exception{
        int slots=Workers.network.availablePermits();
        byte[] chunked="3\r\nabc\r\n2\r\nde\r\n0\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        String header="200 OK\r\nTransfer-Encoding: chunked";
        assertArrayEquals("abcde".getBytes(StandardCharsets.US_ASCII),exchange(header,chunked,5).body);
        assertThrows(IOException.class,()->exchange(header,chunked,4));
        org.jsoup.HttpStatusException error=assertThrows(org.jsoup.HttpStatusException.class,
            ()->exchange("503 Service Unavailable\r\nContent-Length: 8192",new byte[8192],8));
        assertEquals(503,error.getStatusCode());
        assertEquals(slots,Workers.network.availablePermits());
    }
    @Test public void parallelDownloadsShareFourNetworkSlots()throws Exception{
        Method request=CachedNetwork.class.getDeclaredMethod("request",String.class,Map.class,int.class);
        request.setAccessible(true);
        assertEquals(4,Workers.network.availablePermits());
        ExecutorService callers=Executors.newFixedThreadPool(8);
        List<Future<ConditionalHttpCache.Response>> results=new ArrayList<>();
        List<Socket> peers=new ArrayList<>();
        try(ServerSocket server=new ServerSocket(0,8,InetAddress.getByName("127.0.0.1"))){
            server.setSoTimeout(10000);
            String base="http://127.0.0.1:"+server.getLocalPort()+"/";
            for(int i=0;i<8;i++){
                String url=base+i;
                results.add(callers.submit(()->(ConditionalHttpCache.Response)request.invoke(null,url,Collections.emptyMap(),8)));
            }
            for(int batch=0;batch<2;batch++){
                // Keep all four responses pending. A global cap must apply across
                // distinct URLs even if eight callers try to connect at once.
                for(int i=0;i<4;i++){
                    Socket peer=server.accept();peers.add(peer);
                    peer.setSoTimeout(10000);
                    BufferedReader in=new BufferedReader(new InputStreamReader(peer.getInputStream(),StandardCharsets.US_ASCII));
                    for(String line;(line=in.readLine())!=null && !line.isEmpty();){/* read request headers */}
                }
                assertEquals(0,Workers.network.availablePermits());
                if(batch==0){
                    server.setSoTimeout(200);
                    assertThrows(SocketTimeoutException.class,server::accept);
                    server.setSoTimeout(10000);
                }
                for(Socket peer:peers){
                    peer.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok")
                        .getBytes(StandardCharsets.US_ASCII));
                    peer.close();
                }
                peers.clear();
            }
            for(Future<ConditionalHttpCache.Response> reply:results)
                assertArrayEquals(new byte[]{'o','k'},reply.get(10,TimeUnit.SECONDS).body);
            assertEquals(4,Workers.network.availablePermits());
        }finally{
            callers.shutdownNow();
            for(Socket peer:peers)peer.close();
        }
    }

    @Test public void validatorsAndCharsetSurviveTheTransport()throws Exception{
        byte[] body="расписание".getBytes("windows-1251");
        ConditionalHttpCache.Response initial=exchange("200 OK\r\nContent-Type: text/html; charset=windows-1251"
            +"\r\nETag: \"abc\"\r\nContent-Length: "+body.length,body,body.length);
        assertEquals(200,initial.status);assertEquals("\"abc\"",initial.etag);
        assertEquals("windows-1251",initial.charset);assertArrayEquals(body,initial.body);
        assertArrayEquals(body,exchange("200 OK",body,body.length).body);
        ConditionalHttpCache.Response cached=exchange("304 Not Modified\r\nContent-Length: 12345",new byte[0],32);
        assertEquals(304,cached.status);assertNull(cached.body);
        ConditionalHttpCache.Response redirect=exchange("302 Found\r\nLocation: /later",body,32);
        assertEquals(302,redirect.status);assertNull(redirect.body);
    }
}
