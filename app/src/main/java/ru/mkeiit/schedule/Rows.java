package ru.mkeiit.schedule;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.*;
import java.util.*;

/** A record is one week or one small metadata object. A batch commits atomically. */
final class Rows extends SQLiteOpenHelper {
    Rows(Context context) {
        super(context.getApplicationContext(), "offline.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE records (owner TEXT, item TEXT, value BLOB NOT NULL, PRIMARY KEY(owner,item)) WITHOUT ROWID");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int before,int after) {
        throw new IllegalStateException("Unsupported database version");
    }
    Map<String,byte[]> read(String owner) {
        Map<String,byte[]> result=new LinkedHashMap<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT item,value FROM records WHERE owner=?",new String[]{owner})) {
            while(c.moveToNext())result.put(c.getString(0),c.getBlob(1));
        }
        return result;
    }
    List<String> keys(String owner){
        List<String> result=new ArrayList<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT item FROM records WHERE owner=?",new String[]{owner})){
            while(c.moveToNext())result.add(c.getString(0));
        }
        return result;
    }
    List<String> owners(String prefix) {
        List<String> result=new ArrayList<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT DISTINCT owner FROM records WHERE owner LIKE ?",new String[]{prefix+"%"})) {
            while(c.moveToNext())result.add(c.getString(0));
        }
        return result;
    }
    void write(Map<String,Map<String,byte[]>> batch) {
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransactionNonExclusive();
        SQLiteStatement put=null,remove=null;
        try {
            for(Map.Entry<String,Map<String,byte[]>> section:batch.entrySet()){
                for(Map.Entry<String,byte[]> item:section.getValue().entrySet()){
                    SQLiteStatement statement;
                    if(item.getValue()==null){
                        if(remove==null)remove=db.compileStatement("DELETE FROM records WHERE owner=? AND item=?");
                        statement=remove;
                    }else{
                        if(put==null)put=db.compileStatement("INSERT OR REPLACE INTO records VALUES (?,?,?)");
                        put.bindBlob(3,item.getValue());
                        statement=put;
                    }
                    statement.bindString(1,section.getKey());
                    statement.bindString(2,item.getKey());
                    statement.execute();
                }
            }
            db.setTransactionSuccessful();
        } finally {
            try{
                if(put!=null)put.close();
                if(remove!=null)remove.close();
            }finally{db.endTransaction();}
        }
    }
}
