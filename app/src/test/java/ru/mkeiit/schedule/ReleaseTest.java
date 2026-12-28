package ru.mkeiit.schedule;

import android.content.SharedPreferences;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** No external connection, installation or download. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={31,35})
public class ReleaseTest {
    private static final String APK="3SA2-raspisanie-1.35.apk";
    private static final String ASSET="https://github.com/expat2159/mkeiit-3sa2/releases/download/v1.35/"+APK;
    private static final String RELEASE="{\"tag_name\":\"v1.35\",\"assets\":[{\"name\":\""+APK+
        "\",\"browser_download_url\":\""+ASSET+"\"}]}";
    private SharedPreferences prefs;
    private static final class Reply extends HttpURLConnection {
        final Map<String,String> headers=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final byte[] body;
        boolean closed,opened;
        Reply(int status,String text)throws IOException{
            super(new URL("https://example.invalid/"));
            responseCode=status;body=text==null?null:text.getBytes(StandardCharsets.UTF_8);
            if(body!=null)headers.put("Content-Length",String.valueOf(body.length));
        }
        public void connect(){}
        public void disconnect(){closed=true;}
        public boolean usingProxy(){return false;}
        public int getResponseCode(){return responseCode;}
        public String getHeaderField(String name){return headers.get(name);}
        public InputStream getInputStream(){
            opened=true;assertNotNull("status should be handled without a body",body);
            return new ByteArrayInputStream(body);
        }
    }
    @Before public void init(){
        prefs=RuntimeEnvironment.getApplication().getSharedPreferences("updates",0);
        prefs.edit().clear().apply();
    }
    private AppUpdates.Release offer(Reply reply)throws Exception{return AppUpdates.queryRelease(reply,prefs,"1.34");}
    @Test public void conditionalReleaseAndInstall()throws Exception{
        Reply fresh=new Reply(200,RELEASE);fresh.headers.put("ETag","\"abc\"");
        AppUpdates.Release offer=offer(fresh);
        assertTrue(fresh.closed);assertTrue(fresh.opened);
        assertEquals("v1.35",offer.tag);assertEquals(ASSET,offer.url);
        Reply unchanged=new Reply(304,null);unchanged.headers.put("Content-Encoding","gzip");
        assertEquals(ASSET,offer(unchanged).url);
        assertEquals("\"abc\"",unchanged.getRequestProperty("If-None-Match"));
        assertTrue(unchanged.closed);assertFalse(unchanged.opened);
        assertNull(AppUpdates.queryRelease(new Reply(304,null),prefs,"1.35"));
        Reply removed=new Reply(404,null);
        assertNull(offer(removed));assertTrue(removed.closed);
        assertFalse(prefs.contains("etag"));assertFalse(prefs.contains("asset"));
    }
    @Test public void invalidResponseCannotReplaceLastOffer()throws Exception{
        Reply good=new Reply(200,RELEASE);good.headers.put("ETag","\"good\"");offer(good);
        Reply tooLarge=new Reply(200,RELEASE);tooLarge.headers.put("Content-Length","600000");
        Reply other=new Reply(200,RELEASE.replace("expat2159/","another/"));
        for(Reply bad:new Reply[]{tooLarge,other,new Reply(500,null),new Reply(302,null)}){
            assertThrows(IOException.class,()->offer(bad));assertTrue(bad.closed);
            assertEquals("\"good\"",prefs.getString("etag",null));assertEquals(ASSET,prefs.getString("asset",null));
        }
        prefs.edit().putString("asset",ASSET.replace(APK,"unrelated.apk")).apply();
        assertThrows(IOException.class,()->offer(new Reply(304,null)));
        assertFalse(prefs.contains("etag"));
    }
    @Test public void rateLimitsAndRetryWindows()throws Exception{
        long now=System.currentTimeMillis();
        for(int code:new int[]{403,429}){
            Reply limited=new Reply(code,null);limited.headers.put("Retry-After","300");
            assertThrows(IOException.class,()->offer(limited));assertTrue(limited.closed);assertFalse(limited.opened);
            assertFalse(AppUpdates.due(prefs,now+299000));assertTrue(AppUpdates.due(prefs,now+310000));
        }
        prefs.edit().clear().putLong("last_check",now).apply();
        assertFalse(AppUpdates.due(prefs,now+599999));assertTrue(AppUpdates.due(prefs,now+600000));
        assertTrue(AppUpdates.due(prefs,now-1));
        prefs.edit().clear().putLong("retry",now+30000).apply();
        assertFalse(AppUpdates.due(prefs,now));assertTrue(AppUpdates.due(prefs,now+30000));
    }
}
