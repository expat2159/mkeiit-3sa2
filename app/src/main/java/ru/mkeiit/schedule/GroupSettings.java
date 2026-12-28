package ru.mkeiit.schedule;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;

final class GroupSettings {
    // The college catalogue is also available on first launch without a connection.
    private static final String INITIAL =
        "1Б1 2Б1 3Б1 4Б1 3БД1 1ВЕБ1 1ИБ1 1ИБ2 2ИБ1,3 2ИБ2,4 3ИБ1,3 3ИБ2,4 4ИБ1,2 " +
        "1ИИС1 2ИИС1 3ИИС1 1ИРИИ1 2П1,4 2П2,5 2П3,6 3П1,4 3П2,5 3П3 3П6М 4П1 4П2 4П3 " +
        "2ПКД1 3ПКД1 4ПКД1 1РУПО1 1РУПО2 1СА1 2СА1 2СА2 3СА1 3СА2 4СА1,2 3ТД";

    private static SharedPreferences prefs(Context context){
        return context.getSharedPreferences("groups",Context.MODE_PRIVATE);
    }
    static String selected(Context context){
        return prefs(context).getString("selected",Timetable.DEFAULT_GROUP);
    }
    static void select(Context context,String group){
        prefs(context).edit().putString("selected",group).apply();
    }
    static List<String> options(Context context){
        String saved=prefs(context).getString("catalog",null);
        List<String> names=new ArrayList<>(Arrays.asList(saved==null ? INITIAL.split(" ") : saved.split("\n")));
        String current=selected(context);
        if(!names.contains(current))names.add(current);
        return names;
    }
    static void saveCatalog(Context context,Set<String> names){
        if(names.isEmpty())return;
        String catalog=String.join("\n",names);
        SharedPreferences store=prefs(context);
        if(!catalog.equals(store.getString("catalog",null)))store.edit().putString("catalog",catalog).apply();
    }
    static synchronized void saveCatalog(Context context,Repository.Snapshot snapshot){
        if(snapshot.groups.isEmpty())return;
        if(snapshot.groupsComplete)saveCatalog(context,snapshot.groups);
        else{
            Set<String> combined=new LinkedHashSet<>(options(context));
            combined.addAll(snapshot.groups);
            saveCatalog(context,combined);
        }
    }
}
