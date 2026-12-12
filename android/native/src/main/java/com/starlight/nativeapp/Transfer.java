package com.starlight.nativeapp;

import android.database.sqlite.SQLiteDatabase;
import android.util.JsonReader;
import android.util.JsonToken;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import static com.starlight.nativeapp.Library.*;

/** Inspect and import the same bytes. Never materialize the full message list. */
final class Transfer {
    static final class Report {
        int stories,rooms,lines,profiles,characters,entries;
        String scope="",digest="";
        boolean global,natural;
        final Map<String,String> profilesMap=new HashMap<>();
        String info(){
            return "剧情 "+stories+" 部　房间 "+rooms+" 个\n消息 "+lines+" 条　人物 "+characters+" 位\n世界书与进展 "+entries+" 条　文风 "+profiles+" 份\n全局提示词 "+(global?"有":"无")+"　自然文风 "+(natural?"有":"无");
        }
    }
    private final Library library;
    private final Report summary=new Report();
    private final JSONObject settings=new JSONObject();
    private final Set<String> seen=new HashSet<>();
    private final Map<String,String> remap=new HashMap<>();
    private SQLiteDatabase db;
    private JsonReader input;
    private String where="文件头";
    private String format="";
    private int version;
    private boolean restore;

    Transfer(Library library){this.library=library;}
    Report inspect(File file)throws Exception{
        parse(file);
        return summary;
    }
    Report commit(File file,Report checked,boolean replace)throws Exception{
        restore=replace && "all".equals(checked.scope);
        remap.putAll(checked.profilesMap);
        db=library.getWritableDatabase();
        db.beginTransaction();
        try{
            parse(file);
            if(!summary.digest.equals(checked.digest))throw new IOException("备份在核对后发生了变化，请重新选择");
            JSONObject current=library.settings();
            JSONArray profiles=array(current,"styleProfiles");
            JSONArray incoming=array(settings,"styleProfiles");
            for(int i=0;i<incoming.length();i++){
                JSONObject item=incoming.getJSONObject(i);
                String old=item.getString("id");
                if(remap.containsKey(old))profiles.put(item.put("id",remap.get(old)));
            }
            put(current,"styleProfiles",profiles);
            if(restore){
                for(String key:keys(settings)){
                    if(Arrays.asList("styleProfiles","currentAgentId","currentRoomId","apiKeys","apiKey").contains(key))continue;
                    put(current,key,settings.get(key));
                }
                if(!settings.has("storyGlobalPrompt")&&settings.has("globalPrompt"))put(current,"storyGlobalPrompt",settings.getString("globalPrompt"));
                if(!settings.has("storyNaturalStylePrompt")&&settings.has("naturalStylePrompt"))put(current,"storyNaturalStylePrompt",settings.getString("naturalStylePrompt"));
            }
            library.write(db,"",-1,current);
            db.setTransactionSuccessful();
            return summary;
        }finally{db.endTransaction();}
    }
    private void parse(File file)throws Exception{
        if(!file.isFile()||file.length()==0)throw new IOException("文件为空或尚未保存完毕。请等待旧版显示导出成功。");
        if(file.length()>256L*1024*1024)throw new IOException("文件超过旧版的 256 MB 备份上限，请按作品导出");
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(DigestInputStream bytes=new DigestInputStream(new FileInputStream(file),sha);
            JsonReader reader=new JsonReader(new BufferedReader(new InputStreamReader(bytes,StandardCharsets.UTF_8.newDecoder()),32768))){
            input=reader;
            reader.beginObject();
            Set<String> top=new HashSet<>();
            while(reader.hasNext()){
                String key=reader.nextName();
                if(!top.add(key))throw new IOException("文件顶层字段重复");
                switch(key){
                    case "format":format=reader.nextString();break;
                    case "version":version=reader.nextInt();break;
                    case "scope":summary.scope=reader.nextString();break;
                    case "state":state();break;
                    default:reader.skipValue();
                }
            }
            reader.endObject();
            if(reader.peek()!=JsonToken.END_DOCUMENT)throw new IOException("文件末尾有额外内容");
            summary.digest=Arrays.toString(sha.digest());
        }catch(EOFException e){throw new IOException("文件在"+where+"处中断，可能没有写完。请重新导出。");}
        catch(android.util.MalformedJsonException e){throw new IOException("JSON 格式损坏或被截断，位置为"+where+"。请重新导出。");}
        catch(IllegalStateException|NumberFormatException|JSONException e){throw new IOException("备份结构不符合旧版格式，位置为"+where+"。");}
        if(!FORMAT.equals(format)||version!=1)throw new IOException("未识别到星陽作品备份标记，请选择「导出全部数据」生成的 JSON，文风文件不能单独恢复作品。");
        if(!seen.containsAll(Arrays.asList(STORY,ROOM,"styleProfiles")))throw new IOException("文件缺少剧情、房间或文风清单");
        if(!("all".equals(summary.scope)||("story".equals(summary.scope)&&summary.stories==1&&summary.rooms==0)||
            ("room".equals(summary.scope)&&summary.rooms==1&&summary.stories==0)))throw new IOException("作品数量与备份类型不一致");
        summary.global=settings.has("storyGlobalPrompt")||settings.has("globalPrompt");
        summary.natural=settings.has("storyNaturalStylePrompt")||settings.has("naturalStylePrompt");
        JSONArray styles=settings.getJSONArray("styleProfiles");
        summary.profiles=styles.length();
        Map<String,String> existing=new HashMap<>();
        JSONArray local=array(library.settings(),"styleProfiles");
        for(int i=0;i<local.length();i++)existing.put(local.getJSONObject(i).getString("id"),local.getJSONObject(i).toString());
        Set<String> unique=new HashSet<>();
        for(int i=0;i<styles.length();i++){
            JSONObject profile=styles.getJSONObject(i);
            String name=profile.getString("id");
            if(name.isEmpty()||!unique.add(name))throw new IOException("文风档案编号为空或重复");
            if(!existing.containsKey(name))summary.profilesMap.put(name,name);
            else if(!profile.toString().equals(existing.get(name)))summary.profilesMap.put(name,id());
        }
    }
    private void state()throws Exception{
        input.beginObject();
        while(input.hasNext()){
            String key=input.nextName();
            if(!seen.add(key))throw new IOException("备份字段重复");
            where="全局设置";
            if(STORY.equals(key)||ROOM.equals(key)){
                input.beginArray();
                Set<String> ids=new HashSet<>();
                while(input.hasNext()){
                    if(ids.size()>=10000)throw new IOException("作品数量超过上限");
                    work(key,ids);
                }
                input.endArray();
            }else if("apiKey".equals(key)||"apiKeys".equals(key))input.skipValue();
            else settings.put(key,value(0));
        }
        input.endObject();
        stripSecrets(settings);
    }
    private void work(String kind,Set<String> ids)throws Exception{
        String label=STORY.equals(kind)?"剧情 "+(++summary.stories):"房间 "+(++summary.rooms);
        where=label;
        JSONObject item=new JSONObject();
        String dest=id();
        int count=-1;
        input.beginObject();
        while(input.hasNext()){
            String key=input.nextName();
            if(item.has(key))throw new IOException(label+" 含有重复字段");
            if(messages(kind).equals(key)){
                if(count!=-1)throw new IOException(label+" 消息列表重复");
                count=0;
                input.beginArray();
                while(input.hasNext()){
                    where=label+" 的第 "+(count+1)+" 条消息";
                    Object raw=value(0);
                    if(!(raw instanceof JSONObject))throw new IOException(where+" 不是有效消息");
                    JSONObject line=(JSONObject)raw;
                    if(!(line.opt("content") instanceof String)||!Arrays.asList("user","system","assistant").contains(line.optString("role")))
                        throw new IOException(where+" 的正文或角色无效");
                    stripSecrets(line);
                    if(db!=null)library.write(db,dest,count,line);
                    count++;summary.lines++;
                }
                input.endArray();
                where=label;
            }else item.put(key,value(0));
        }
        input.endObject();
        if(count<0||item.optString("id").isEmpty()||!ids.add(item.optString("id")))throw new IOException(label+" 缺少消息清单或编号重复");
        stripSecrets(item);
        JSONObject book=object(item,"worldBook");
        summary.entries+=array(book,"initialEntries").length()+array(book,"progressEntries").length();
        summary.characters+=array(item,STORY.equals(kind)?"characters":"participants").length();
        if(db==null)return;
        item.put("id",dest);
        mapProfiles(item);
        if(item.optJSONObject("autoBuild")!=null)item.getJSONObject("autoBuild").put("mode","paused");
        library.write(db,dest,-1,item);
        db.execSQL("INSERT INTO works VALUES(?,?,?,?,?,?)",new Object[]{dest,kind,item.optString("name"),item.optString("subtitle"),item.optLong("updatedAt",System.currentTimeMillis()),count});
    }
    private void mapProfiles(Object v)throws JSONException{
        if(v instanceof JSONObject){
            JSONObject obj=(JSONObject)v;
            for(String key:keys(obj)){
                if(("profileId".equals(key)||"sourceProfileId".equals(key))&&remap.containsKey(obj.optString(key)))
                    obj.put(key,remap.get(obj.optString(key)));
                else mapProfiles(obj.get(key));
            }
        }else if(v instanceof JSONArray){
            JSONArray a=(JSONArray)v;
            for(int i=0;i<a.length();i++)mapProfiles(a.get(i));
        }
    }
    private Object value(int depth)throws Exception{
        if(depth>64)throw new IOException("备份内容嵌套过深");
        switch(input.peek()){
            case BEGIN_OBJECT:
                JSONObject o=new JSONObject();
                input.beginObject();
                while(input.hasNext()){
                    String key=input.nextName();
                    if(o.has(key))throw new IOException(where+" 的字段重复");
                    o.put(key,value(depth+1));
                }
                input.endObject();return o;
            case BEGIN_ARRAY:
                JSONArray a=new JSONArray();
                input.beginArray();
                while(input.hasNext())a.put(value(depth+1));
                input.endArray();return a;
            case NUMBER:
                String raw=input.nextString();
                try{return Long.parseLong(raw);}catch(NumberFormatException decimal){return Double.parseDouble(raw);}
            case BOOLEAN:return input.nextBoolean();
            case STRING:return input.nextString();
            case NULL:input.nextNull();return JSONObject.NULL;
            default:throw new IOException(where+" 的 JSON 格式不正确");
        }
    }
}
