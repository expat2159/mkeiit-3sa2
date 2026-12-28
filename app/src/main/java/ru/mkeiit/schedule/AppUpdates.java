package ru.mkeiit.schedule;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.os.Handler;
import android.os.Looper;
import android.net.Uri;
import android.os.Environment;
import java.io.IOException;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import java.util.concurrent.ExecutorService;
import java.lang.ref.WeakReference;
import org.json.*;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

/** Checks only published releases of this application. */
public final class AppUpdates {
    private static final String REPO="expat2159/mkeiit-3sa2";
    private static final String API="https://api.github.com/repos/"+REPO+"/releases/latest";
    private static final long INTERVAL=10L*60*1000;
    private static boolean checking,manualChecking;
    private static java.lang.ref.WeakReference<MainActivity> manualActivity;
    private static final Handler handler=new Handler(Looper.getMainLooper());
    private static final ExecutorService downloads=Workers.pool(1);
    private AppUpdates(){}
    static int compare(String a,String b){
        if(!a.matches("v?\\d+(\\.\\d+){0,3}") || !b.matches("v?\\d+(\\.\\d+){0,3}"))return 0;
        String[] x=a.replaceFirst("^v","").split("\\."),y=b.replaceFirst("^v","").split("\\.");
        try{for(int i=0;i<Math.max(x.length,y.length);i++){long n=i<x.length?Long.parseLong(x[i]):0,m=i<y.length?Long.parseLong(y[i]):0;if(n!=m)return n>m?1:-1;}}catch(NumberFormatException e){return 0;}return 0;
    }
    static String assetUrl(String tag,JSONArray assets)throws JSONException{
        for(int i=0;i<assets.length();i++){
            JSONObject asset=assets.getJSONObject(i);String name=asset.optString("name"),url=asset.optString("browser_download_url");
            if(validAsset(tag,name,url))return url;
        }
        return null;
    }
    static final class Release {
        final String tag,url;
        Release(String tag,String url){this.tag=tag;this.url=url;}
    }
    private static boolean validAsset(String tag,String name,String url){
        return name.matches("3SA2-raspisanie-[0-9.]+\\.apk")
            && url.equals("https://github.com/"+REPO+"/releases/download/"+tag+"/"+name);
    }
    private static long rateLimitEnd(HttpURLConnection response){
        long now=System.currentTimeMillis(),until=now+60000;
        String after=response.getHeaderField("Retry-After");
        if(after!=null)try{
            until=Math.max(until,now+Math.min(86400,Math.max(0,Long.parseLong(after)))*1000L);
        }catch(NumberFormatException ignored){}
        String reset=response.getHeaderField("X-RateLimit-Reset");
        if("0".equals(response.getHeaderField("X-RateLimit-Remaining")) && reset!=null)try{
            until=Math.max(until,Math.multiplyExact(Long.parseLong(reset),1000L));
        }catch(NumberFormatException|ArithmeticException ignored){}
        return until;
    }
    // A cached offer still has to match this repository and the installed version.
    // Read a body only for 200, and release the connection on all status paths.
    static Release queryRelease(HttpURLConnection response,SharedPreferences prefs,String installed)throws IOException,JSONException{
        try{
            long deadline=CachedNetwork.configure(response,"MKEIIT-3SA2-Android",15000);
            response.setRequestProperty("Accept","application/vnd.github+json");
            String cached=prefs.getString("tag",null),validator=prefs.getString("etag",null);
            if(cached!=null && validator!=null)response.setRequestProperty("If-None-Match",validator);
            int status=response.getResponseCode();
            if(status==429 || status==403 && ("0".equals(response.getHeaderField("X-RateLimit-Remaining"))
                    || response.getHeaderField("Retry-After")!=null)){
                prefs.edit().putLong("rate_limit_until",rateLimitEnd(response)).apply();
                throw new RateLimited();
            }
            if(status==404){
                prefs.edit().remove("tag").remove("etag").remove("asset").apply();
                return null;
            }
            if(status==304 && cached!=null && validator!=null){
                if(compare(cached,installed)<=0)return null;
                String url=prefs.getString("asset","");
                if(!validAsset(cached,url.substring(url.lastIndexOf('/')+1),url)){
                    prefs.edit().remove("etag").apply();
                    throw new IOException("APK не найден");
                }
                return new Release(cached,url);
            }
            if(status!=200)throw new IOException("HTTP "+status);
            byte[] body;
            try(InputStream input=response.getInputStream()){
                body=CachedNetwork.readBody(input,response,512*1024,deadline);
            }
            JSONObject release=new JSONObject(new String(body,StandardCharsets.UTF_8));
            String tag=release.optString("tag_name");
            if(!tag.matches("v?\\d+(\\.\\d+){0,3}"))throw new IOException("Некорректная версия");
            String url=null;
            if(compare(tag,installed)>0){
                url=assetUrl(tag,release.getJSONArray("assets"));
                if(url==null)throw new IOException("APK не найден");
            }
            prefs.edit().putString("tag",tag).putString("etag",response.getHeaderField("ETag")).putString("asset",url).apply();
            return url==null?null:new Release(tag,url);
        }finally{response.disconnect();}
    }
    static boolean due(SharedPreferences prefs,long now){
        long last=prefs.getLong("last_check",0),retry=prefs.getLong("retry",0);
        return now>=prefs.getLong("rate_limit_until",0)
            && !(last>0 && last<=now && now-last<INTERVAL)
            && !(retry>now && retry-now<=Repository.MAX_RETRY);
    }
    public static void check(Activity activity,boolean manual){
        synchronized(AppUpdates.class){
            if(checking){if(manual && activity instanceof MainActivity){manualChecking=true;manualActivity=new java.lang.ref.WeakReference<>((MainActivity)activity);((MainActivity)activity).showUpdateCheckProgress();}return;}
            checking=true;
        }
        Context app=activity.getApplicationContext();
        long now=System.currentTimeMillis();
        SharedPreferences releasePrefs=app.getSharedPreferences("updates",0);
        if(now<releasePrefs.getLong("rate_limit_until",0)){
            synchronized(AppUpdates.class){checking=false;}
            if(manual)show(activity,"Проверка обновлений","GitHub временно ограничил количество запросов. Попробуйте позже.");
            return;
        }
        if(!manual && !due(releasePrefs,now)){
            synchronized(AppUpdates.class){checking=false;}
            return;
        }
        if(manual && activity instanceof MainActivity){
            synchronized(AppUpdates.class){manualChecking=true;manualActivity=new java.lang.ref.WeakReference<>((MainActivity)activity);}
            ((MainActivity)activity).showUpdateCheckProgress();
        }
        WeakReference<Activity> source=new WeakReference<>(activity);
        new Thread(()->{
            String version=null,url=null,error=null;boolean current=false;
            try{
                String installed=app.getPackageManager().getPackageInfo(app.getPackageName(),0).versionName;
                Release offer=queryRelease((HttpURLConnection)URI.create(API).toURL().openConnection(),releasePrefs,installed);
                SharedPreferences.Editor success=releasePrefs.edit().remove("retry").remove("failures").remove("rate_limit_until");
                if(offer==null){
                    current=true;
                    success.putLong("last_check",System.currentTimeMillis());
                }else{version=offer.tag;url=offer.url;}
                success.apply();
            }catch(RateLimited e){error="GitHub временно ограничил количество запросов. Попробуйте позже.";}
            catch(Exception e){
                int failures=Math.min(6,releasePrefs.getInt("failures",0)+1);
                releasePrefs.edit().putInt("failures",failures).putLong("retry",System.currentTimeMillis()+(15000L<<failures)).apply();
                error="Не удалось проверить обновление. Проверьте интернет и попробуйте снова.";}
            final String newVersion=version,download=url,problem=error;final boolean upToDate=current;
            handler.post(()->{
                MainActivity target;boolean showResult;
                synchronized(AppUpdates.class){
                    checking=false;showResult=manualChecking;
                    target=manualActivity==null?null:manualActivity.get();manualChecking=false;manualActivity=null;
                }
                if(target==null && source.get() instanceof MainActivity)target=(MainActivity)source.get();
                if(target==null)return;
                target.closeUpdateCheckProgress();
                if(target.isFinishing()||target.isDestroyed() || !target.isUpdateForeground())return;
                final MainActivity screen=target;
                if(newVersion!=null){
                    app.getSharedPreferences("updates",0).edit().putLong("last_check",System.currentTimeMillis()).apply();
                    screen.showUpdateDialog("Доступно обновление "+newVersion,"Скачать новую версию приложения?","Позже","Скачать",()->download(screen,download,newVersion));
                }else if(showResult && (problem!=null || upToDate))show(screen,"Обновление приложения",problem!=null?problem:"Установлена последняя версия.");
            });
        },"app-update-check").start();
    }
    private static final class RateLimited extends IOException {private static final long serialVersionUID=1L;}
    private static void show(Activity activity,String title,String message){
        if(activity instanceof MainActivity)((MainActivity)activity).showUpdateDialog(title,message);
    }
    private static void download(Activity screen,String url,String version){
        Context app=screen.getApplicationContext();
        WeakReference<Activity> ref=new WeakReference<>(screen);
        downloads.execute(()->{
            try{
                boolean existing=enqueue(app,url,version);
                handler.post(()->{Activity a=ref.get();if(a!=null)track(a,existing);});
            }catch(Exception e){
                handler.post(()->{Activity a=ref.get();if(a!=null)show(a,"Обновление приложения","Не удалось начать загрузку. Попробуйте снова.");});
            }
        });
    }
    private static boolean enqueue(Context activity,String url,String version){
            DownloadManager manager=(DownloadManager)activity.getSystemService(Context.DOWNLOAD_SERVICE);
            DownloadManager.Request request=new DownloadManager.Request(Uri.parse(url));
            request.setTitle("МКЭиИТ расписание "+version).setDescription("Скачивание обновления приложения")
                .setMimeType("application/vnd.android.package-archive").setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(activity,Environment.DIRECTORY_DOWNLOADS,"3SA2-raspisanie-"+version+".apk");
            android.content.SharedPreferences prefs=activity.getSharedPreferences("updates",0);
            long previous=prefs.getLong("download_id",-1);
            if(version.equals(prefs.getString("download_version","")) && previous!=-1){
                try(android.database.Cursor cursor=manager.query(new DownloadManager.Query().setFilterById(previous))){
                    if(cursor!=null && cursor.moveToFirst()){
                        int state=cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                        if(state!=DownloadManager.STATUS_FAILED){
                            return true;
                        }
                    }
                }
            }
            if(previous!=-1)manager.remove(previous);
            long id=manager.enqueue(request);prefs.edit().putLong("download_id",id).putString("download_version",version).putString("download_url",url).remove("offered_id").remove("failed_id").putBoolean("waiting_permission",false).apply();
            return false;
    }
    public static void resume(Activity activity){
        synchronized(AppUpdates.class){if(checking && manualChecking && activity instanceof MainActivity){manualActivity=new java.lang.ref.WeakReference<>((MainActivity)activity);((MainActivity)activity).showUpdateCheckProgress();}}
        track(activity,false);
    }
    public static void pause(Activity activity){
        if(!(activity instanceof MainActivity))return;
        MainActivity screen=(MainActivity)activity;
        if(screen.downloadMonitor!=null)screen.downloadMonitor.stop();
        screen.closeDownloadProgress();
    }
    static boolean shouldTrack(SharedPreferences prefs,long id){
        return id>=0 && id==prefs.getLong("download_id",-1) && id!=prefs.getLong("failed_id",-1);
    }
    static boolean needsQuery(SharedPreferences prefs,long id,boolean manual){
        return shouldTrack(prefs,id) && (manual || prefs.getLong("offered_id",-1)!=id
            || prefs.getBoolean("waiting_permission",false));
    }
    // Called on the main thread. Retain the old download ID so an explicit retry can remove it.
    static boolean reportFailure(SharedPreferences prefs,long id){
        if(!shouldTrack(prefs,id))return false;
        prefs.edit().putLong("failed_id",id).apply();
        return true;
    }
    private static void track(Activity activity,boolean manual){
        if(!(activity instanceof MainActivity) || !((MainActivity)activity).isUpdateForeground() || activity.isFinishing() || activity.isDestroyed())return;
        SharedPreferences prefs=activity.getSharedPreferences("updates",0);
        long id=prefs.getLong("download_id",-1);
        String version=prefs.getString("download_version","");
        try{if(!needsQuery(prefs,id,manual) || compare(version,activity.getPackageManager().getPackageInfo(activity.getPackageName(),0).versionName)<=0)return;}
        catch(Exception e){return;}
        pause(activity);
        MainActivity screen=(MainActivity)activity;
        screen.downloadMonitor=new Monitor(screen,id,version,manual);
        screen.downloadMonitor.start();
    }
    static final class Monitor extends BroadcastReceiver implements Runnable {
        private final MainActivity screen;
        final long id;
        final String version;
        final boolean manual;
        boolean registered;
        int lastPercent=-2;
        Monitor(MainActivity screen,long id,String version,boolean manual){
            this.screen=screen;this.id=id;this.version=version;this.manual=manual;
        }
        void start(){
            IntentFilter filter=new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
            try{
                int flags=android.os.Build.VERSION.SDK_INT>=33?Context.RECEIVER_EXPORTED:0;
                screen.registerReceiver(this,filter,flags);
                registered=true;
            }catch(RuntimeException ignored){}
            run();
        }
        void stop(){
            handler.removeCallbacks(this);
            if(registered){screen.unregisterReceiver(this);registered=false;}
            if(screen.downloadMonitor==this)screen.downloadMonitor=null;
        }
        @Override public void onReceive(Context c,Intent intent){
            // A broadcast is only a wake-up. The system download record decides the outcome.
            if(DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())
                && intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID,-1)==id)run();
        }
        @Override public void run(){
            handler.removeCallbacks(this);
            if(screen.downloadMonitor!=this)return;
            DownloadManager manager=screen.getSystemService(DownloadManager.class);
            downloads.execute(()->{
                try(android.database.Cursor cursor=manager.query(new DownloadManager.Query().setFilterById(id))){
                    if(cursor==null){handler.post(()->finish(0));return;}
                    if(!cursor.moveToFirst()){handler.post(()->finish(-1));return;}
                    int status=cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    if(status==DownloadManager.STATUS_SUCCESSFUL || status==DownloadManager.STATUS_FAILED){
                        handler.post(()->finish(status));return;
                    }
                    long done=cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                    long total=cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                    handler.post(()->{
                        if(screen.downloadMonitor!=this)return;
                        int percent=total<=0?-1:(int)(100.0*done/total);
                        if(percent!=lastPercent){lastPercent=percent;screen.showDownloadProgress(version,done,total);}
                        handler.removeCallbacks(this);
                        if(!screen.updateProgressHidden || !registered)handler.postDelayed(this,screen.updateProgressHidden?5000:500);
                    });
                }catch(Exception e){handler.post(()->finish(0));}
            });
        }
        private void finish(int status){
            if(screen.downloadMonitor!=this)return;
            pause(screen);
            SharedPreferences prefs=screen.getSharedPreferences("updates",0);
            if(!shouldTrack(prefs,id))return;
            if(status==DownloadManager.STATUS_SUCCESSFUL){
                if(prefs.getBoolean("waiting_permission",false)){
                    prefs.edit().putBoolean("waiting_permission",false).apply();
                    install(screen,id);
                }else if(prefs.getLong("offered_id",-1)!=id)install(screen,id);
                else if(manual)screen.showUpdateDialog("Обновление готово","Обновление скачано и готово к установке.","Установить",()->install(screen,id));
            }else if(status==DownloadManager.STATUS_FAILED){
                if(!reportFailure(prefs,id))return;
                String url=prefs.getString("download_url","");
                screen.showUpdateDialog("Ошибка загрузки","Не удалось скачать обновление. Проверьте интернет и попробуйте снова.","Повторить",()->{
                    if(!url.isEmpty())download(screen,url,version);else check(screen,true);
                });
            }else{
                // A missing record has been removed from DownloadManager. A transient
                // provider error (status 0) should still be retried on the next resume.
                if(status==-1)prefs.edit().remove("download_id").remove("download_version").remove("download_url")
                    .remove("offered_id").remove("waiting_permission").apply();
                if(manual)screen.showUpdateDialog("Ошибка загрузки","Не удалось проверить загрузку.","Повторить",()->check(screen,true));
            }
        }
    }
    private static void permissionDialog(Activity activity,long id){
        activity.getSharedPreferences("updates",0).edit().putLong("offered_id",id).apply();
        ((MainActivity)activity).showUpdateDialog("Разрешение на установку","Для установки обновления разрешите этому приложению устанавливать приложения из этого источника.","Настройки",()->{
            try{activity.getSharedPreferences("updates",0).edit().putBoolean("waiting_permission",true).apply();activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.getPackageName())));}
            catch(Exception e){activity.getSharedPreferences("updates",0).edit().putBoolean("waiting_permission",false).apply();show(activity,"Не удалось открыть настройки","Разрешите установку из этого источника в настройках телефона и попробуйте ещё раз.");}
        });
    }
    private static void install(Activity activity,long id){
        if(!activity.getPackageManager().canRequestPackageInstalls()){permissionDialog(activity,id);return;}
        DownloadManager manager=activity.getSystemService(DownloadManager.class);
        downloads.execute(()->{
            Uri result;
            try{result=manager.getUriForDownloadedFile(id);}catch(RuntimeException e){result=null;}
            Uri uri=result;
            handler.post(()->{
                if(((MainActivity)activity).isUpdateForeground() && !activity.isDestroyed())openInstaller(activity,id,uri);
            });
        });
    }
    private static void openInstaller(Activity activity,long id,Uri uri){
        try{
            if(uri==null)throw new IOException("APK недоступен");
            Intent intent=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.getSharedPreferences("updates",0).edit().putLong("offered_id",id).putBoolean("waiting_permission",false).apply();activity.startActivity(intent);
        }catch(Exception e){((MainActivity)activity).showUpdateDialog("Не удалось открыть установщик","Повторите проверку обновлений и выберите установку.","Повторить",()->check(activity,true));}
    }

}
