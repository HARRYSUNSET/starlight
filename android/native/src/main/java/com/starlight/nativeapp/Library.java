package com.starlight.nativeapp;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class Library extends SQLiteOpenHelper {
    static final String STORY = "agents";
    static final String ROOM = "rooms";
    static final String FORMAT = "starlight-backup";
    private static final int CHUNK = 256 * 1024;

    Library(Context context) {
        super(context, "native-library.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE works (id TEXT PRIMARY KEY, kind TEXT NOT NULL, name TEXT NOT NULL, subtitle TEXT, updated INTEGER, count INTEGER)");
        db.execSQL("CREATE TABLE parts (owner TEXT, pos INTEGER, part INTEGER, value BLOB NOT NULL, PRIMARY KEY(owner,pos,part))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int before, int after) {
        throw new IllegalStateException("无法识别此数据库版本");
    }

    static String messages(String kind) {
        return ROOM.equals(kind) ? "messages" : "conversations";
    }

    static JSONArray array(JSONObject obj, String key) {
        JSONArray list = obj.optJSONArray(key);
        return list == null ? new JSONArray() : list;
    }

    static JSONObject object(JSONObject obj, String key) {
        JSONObject value = obj.optJSONObject(key);
        return value == null ? new JSONObject() : value;
    }

    static JSONObject json(Object... pairs) {
        try {
            JSONObject item = new JSONObject();
            for (int i = 0; i < pairs.length; i += 2) item.put((String) pairs[i], pairs[i+1]);
            return item;
        } catch (JSONException bad) {
            throw new IllegalArgumentException(bad);
        }
    }

    static String id() { return UUID.randomUUID().toString(); }

    static List<String> keys(JSONObject object) {
        List<String> names = new ArrayList<>();
        java.util.Iterator<String> iterator = object.keys();
        while (iterator.hasNext()) names.add(iterator.next());
        return names;
    }

    static JSONObject put(JSONObject target, String key, Object value) {
        try { return target.put(key,value); }
        catch (JSONException invalid) { throw new IllegalArgumentException(invalid); }
    }

    static JSONObject copy(JSONObject source) {
        JSONObject clone=new JSONObject();
        for(String key:keys(source))put(clone,key,copyValue(source.opt(key)));
        return clone;
    }

    private static Object copyValue(Object value){
        if(value instanceof JSONObject)return copy((JSONObject)value);
        if(value instanceof JSONArray){
            JSONArray clone=new JSONArray(),source=(JSONArray)value;
            for(int i=0;i<source.length();i++)clone.put(copyValue(source.opt(i)));
            return clone;
        }
        return value;
    }

    static JSONObject snapshot(JSONObject source, String kind, int changed) {
        String field = messages(kind);
        JSONObject meta = new JSONObject();
        for (String key : keys(source)) if (!field.equals(key)) put(meta,key,source.opt(key));
        JSONArray history = array(source, field);
        JSONArray tail = new JSONArray();
        for (int i=0;i<history.length();i++) tail.put(i<changed ? JSONObject.NULL : copy(history.optJSONObject(i)));
        return put(copy(meta),field,tail);
    }

    List<JSONObject> list(String kind) {
        List<JSONObject> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,name,subtitle,count FROM works WHERE kind=? ORDER BY updated DESC,rowid DESC", new String[]{kind})) {
            while (c.moveToNext()) result.add(json("id", c.getString(0), "name", c.getString(1),
                    "subtitle", c.getString(2), "count", c.getInt(3)));
        }
        return result;
    }

    // Split large pictures and long replies below the Android CursorWindow limit.
    void write(SQLiteDatabase db, String owner, int pos, JSONObject value) {
        byte[] data = value.toString().getBytes(StandardCharsets.UTF_8);
        db.delete("parts", "owner=? AND pos=?", new String[]{owner, String.valueOf(pos)});
        for (int offset = 0; offset < data.length; offset += CHUNK) {
            ContentValues row = new ContentValues();
            row.put("owner", owner);
            row.put("pos", pos);
            row.put("part", offset / CHUNK);
            row.put("value", java.util.Arrays.copyOfRange(data, offset, Math.min(offset+CHUNK, data.length)));
            db.insertOrThrow("parts", null, row);
        }
    }

    private JSONObject read(String owner, int pos) throws JSONException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT value FROM parts WHERE owner=? AND pos=? ORDER BY part", new String[]{owner, String.valueOf(pos)})) {
            while (c.moveToNext()) {
                byte[] bytes = c.getBlob(0);
                data.write(bytes, 0, bytes.length);
            }
        }
        if (data.size() == 0) {
            if (owner.isEmpty()) return new JSONObject();
            throw new JSONException("记录缺失，已停止读取");
        }
        return new JSONObject(new String(data.toByteArray(), StandardCharsets.UTF_8));
    }

    JSONObject settings() throws JSONException { return read("", -1); }
    void settings(JSONObject value) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            write(db, "", -1, value);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    JSONObject load(String id, String kind) throws JSONException {
        JSONObject work = read(id, -1);
        JSONArray history = new JSONArray();
        int count;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT count FROM works WHERE id=? AND kind=?", new String[]{id,kind})) {
            if (!c.moveToFirst()) throw new JSONException("找不到作品");
            count = c.getInt(0);
        }
        try (Cursor c=getReadableDatabase().rawQuery(
                "SELECT pos,part,value FROM parts WHERE owner=? AND pos>=0 ORDER BY pos,part",new String[]{id})) {
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            int next=0;
            while(c.moveToNext()){
                if(c.getInt(0)!=history.length() && data.size()>0){
                    history.put(new JSONObject(data.toString(StandardCharsets.UTF_8.name())));
                    data.reset();
                    next=0;
                }
                if(c.getInt(0)!=history.length() || c.getInt(1)!=next++)throw new JSONException("消息分片缺失");
                byte[] bytes=c.getBlob(2);
                data.write(bytes,0,bytes.length);
            }
            if(data.size()>0)history.put(new JSONObject(data.toString(StandardCharsets.UTF_8.name())));
        }catch(java.io.UnsupportedEncodingException impossible){throw new AssertionError(impossible);}
        if(history.length()!=count)throw new JSONException("消息数量不匹配");
        return work.put(messages(kind), history);
    }

    void save(JSONObject work, String kind, int firstChanged) throws JSONException {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            store(db, work, kind, firstChanged);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    private void store(SQLiteDatabase db, JSONObject work, String kind, int firstChanged) throws JSONException {
        String id = work.getString("id");
        if (id.isEmpty()) throw new JSONException("作品标识为空");
        String field = messages(kind);
        JSONArray history = work.getJSONArray(field);
        JSONObject metadata = new JSONObject();
        for (String key : keys(work)) if (!key.equals(field)) metadata.put(key, work.get(key));
        write(db, id, -1, metadata);
        for (int i = Math.max(0,firstChanged); i < history.length(); i++)
            write(db, id, i, history.getJSONObject(i));
        db.delete("parts", "owner=? AND pos>=?", new String[]{id,String.valueOf(history.length())});
        db.execSQL("INSERT OR REPLACE INTO works VALUES(?,?,?,?,?,?)", new Object[]{
                id,kind,work.optString("name"),work.optString("subtitle"),System.currentTimeMillis(),history.length()});
    }

    void delete(String id) {
        if (id.isEmpty()) throw new IllegalArgumentException("作品标识为空");
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("parts","owner=?",new String[]{id});
            db.delete("works","id=?",new String[]{id});
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    static void stripSecrets(Object value) throws JSONException {
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject)value;
            obj.remove("apiKey");
            obj.remove("apiKeys");
            for (String key : keys(obj)) {
                if ("__proto__".equals(key) || "constructor".equals(key) || "prototype".equals(key) || "$starlightAsset".equals(key))
                    throw new JSONException("无效的备份属性");
                stripSecrets(obj.get(key));
            }
        } else if (value instanceof JSONArray) {
            JSONArray list = (JSONArray)value;
            for (int i=0; i<list.length(); i++) stripSecrets(list.get(i));
        }
    }

    void export(java.io.OutputStream output) throws java.io.IOException, JSONException {
        java.io.Writer writer=new java.io.BufferedWriter(new java.io.OutputStreamWriter(output,StandardCharsets.UTF_8));
        JSONObject state = settings();
        state.put("styleProfiles",array(state,"styleProfiles"));
        stripSecrets(state);
        JSONObject header=json("format",FORMAT,"version",1,"scope","all","appVersion","4.0.0",
                "createdAt",new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US).format(new java.util.Date()));
        String start=header.toString();
        writer.write(start,0,start.length()-1);
        writer.write(",\"state\":{");
        for(String key:keys(state)){
            if(STORY.equals(key)||ROOM.equals(key))continue;
            String single=json(key,state.get(key)).toString();
            writer.write(single,1,single.length()-2);
            writer.write(",");
        }
        for (String kind : new String[]{STORY,ROOM}) {
            if(ROOM.equals(kind))writer.write(",");
            writer.write(JSONObject.quote(kind)+":[");
            boolean first=true;
            for (JSONObject item : list(kind)){
                if(!first)writer.write(",");
                first=false;
                String owner=item.getString("id");
                JSONObject work=read(owner,-1);
                stripSecrets(work);
                String metadata=work.toString();
                writer.write(metadata,0,metadata.length()-1);
                writer.write(","+JSONObject.quote(messages(kind))+":[");
                for(int i=0;i<item.getInt("count");i++){
                    if(i>0)writer.write(",");
                    JSONObject line=read(owner,i);
                    stripSecrets(line);
                    writer.write(line.toString());
                }
                writer.write("]}");
            }
            writer.write("]");
        }
        writer.write("}}");
        writer.flush();
    }

}
