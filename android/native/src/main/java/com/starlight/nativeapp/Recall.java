package com.starlight.nativeapp;

import org.json.*;
import java.util.*;
import static com.starlight.nativeapp.Library.*;

/** Same token estimate as the 3.7 series. End indices exclude the last boundary. */
final class Recall {
    static int tokens(String text){
        if(text.isEmpty())return 0;
        int cjk=0;
        for(int i=0;i<text.length();i++){
            char c=text.charAt(i);
            if(c>=0x3400&&c<=0x9fff||c>=0xf900&&c<=0xfaff||c>=0x3040&&c<=0x30ff||c>=0xac00&&c<=0xd7af)cjk++;
        }
        return (int)Math.ceil(cjk*1.15+(text.length()-cjk)/3.6+4);
    }
    static int cost(JSONArray lines,int i){return tokens(lines.optJSONObject(i).optString("content"))+6;}
    static boolean boundary(JSONArray lines,int end,boolean room){
        JSONObject last=lines.optJSONObject(end-1);
        if(last==null)return false;
        if(!room)return "assistant".equals(last.optString("role"));
        JSONObject next=lines.optJSONObject(end);
        if(next==null)return true;
        if(!last.isNull("turnId")&&!next.isNull("turnId"))return !last.optString("turnId").equals(next.optString("turnId"));
        return "user".equals(next.optString("role"))||"narration".equals(next.optString("kind"))||"assistant".equals(last.optString("role"));
    }
    static int recent(JSONArray lines,int end,int limit,int budget){
        int i=end;
        while(i>0&&end-i<limit){
            int n=cost(lines,i-1);
            if(n>budget && i<end)break;
            budget-=n;i--;
        }
        return i;
    }
    static int liveStart(JSONArray lines,int end,JSONObject conf,JSONObject memory,boolean room){
        int depth=Math.max(1,conf.optInt("nativeDepth",room?800:1200));
        int start=recent(lines,end,depth,conf.optInt("liveContextTokenBudget",120000));
        int covered=conf.optBoolean("enabled",true)?Math.max(0,Math.min(end,memory.optInt("summarizedUntil"))):0;
        start=Math.max(start,Math.min(covered,Math.max(0,end-2)));
        if(room&&start>0&&!boundary(lines,start,true)){
            int aligned=start;
            while(aligned<end&&!boundary(lines,aligned,true))aligned++;
            if(aligned<end)return aligned;
            while(start>0&&!boundary(lines,start,true))start--;
        }
        return start;
    }
    static int roomChunk(JSONArray lines,int start,JSONObject conf){
        int n=lines.length();
        boolean expanded="expanded".equals(conf.optString("roomContextProfile"));
        int budget=Math.min(conf.optInt("liveContextTokenBudget",120000),expanded?Integer.MAX_VALUE:16000);
        int limit=expanded?800:240;
        if(recent(lines,n,limit,budget)<=start)return start;
        int target=recent(lines,n,limit*3/4,budget*3/4);
        while(target<n&&target>0&&!boundary(lines,target,true))target++;
        if(target==n)while(target>start&&!boundary(lines,--target,true)){}
        int end=start,total=0;
        for(int i=start;i<target;i++){
            total+=cost(lines,i);
            if(total>conf.optInt("maxChunkTokens",24000)&&end>start)break;
            if(boundary(lines,i+1,true))end=i+1;
        }
        return end;
    }
    static int chunk(JSONArray lines,int start,JSONObject conf,boolean room){
        int n=lines.length();
        if(n-start<=4)return start;
        int eligible=Math.min(n-4,recent(lines,n,n-start,conf.optInt("recentTokenBudget",48000)));
        while(eligible>start&&!boundary(lines,eligible,room))eligible--;
        int total=0,cut=start,min=conf.optInt("minChunkTokens",12000),max=conf.optInt("maxChunkTokens",24000);
        for(int i=start;i<eligible;i++){
            total+=cost(lines,i);
            if((total<=max||cut==start)&&boundary(lines,i+1,room))cut=i+1;
            if(total>max&&total>=min&&cut>start)break;
        }
        return total<min?start:cut;
    }

    static String clip(String text,int budget){
        if(budget<8)return "";
        if(tokens(text)<=budget)return text;
        int l=0,h=text.length();
        while(l<h){
            int m=(l+h+1)/2;
            if(tokens(text.substring(0,m))<=budget-2)l=m;else h=m-1;
        }
        if(l>0&&Character.isHighSurrogate(text.charAt(l-1)))l--;
        return text.substring(0,l)+"…";
    }
    private static Set<String> terms(String text){
        Set<String> terms=new HashSet<>();
        String s=text.substring(Math.max(0,text.length()-2400)).toLowerCase(Locale.ROOT);
        for(String part:s.split("[^\\p{L}\\p{N}]+")){
            if(part.length()<2)continue;
            if(part.charAt(0)<128)terms.add(part);
            else for(int i=1;i<part.length();i++)terms.add(part.substring(i-1,i+1));
        }
        return terms;
    }
    static int similarity(Set<String> query,String value){
        if(query.isEmpty())return 0;
        int score=0;
        for(String term:terms(value))if(query.contains(term))score++;
        return Math.min(40,score);
    }
    static final class Item {
        int score,seq;
        String body;
        Item(int score,int seq,String body){this.score=score;this.seq=seq;this.body=body;}
    }
    static String context(JSONObject memory,JSONObject conf,String query,String viewer,int end,int budget){
        if(!conf.optBoolean("enabled",true)||budget<=0)return "";
        Set<String> search=terms(query);
        List<Item> candidates=new ArrayList<>(),relevant=new ArrayList<>();
        if(!memory.optBoolean("coreNeedsReview")&&memory.optInt("coreSourceEnd",0)<=end&&!memory.optString("core").trim().isEmpty())
            candidates.add(new Item(500,0,"【核心记忆】\n"+memory.optString("core")));
        for(String key:new String[]{"segments","facts","timeline"}){
            JSONArray items=array(memory,key);
            int count=0;
            Set<String> states=new HashSet<>();
            for(int i=items.length()-1;i>=0;i--){
                JSONObject x=items.optJSONObject(i);
                if(x==null||!x.optBoolean("enabled",true)||x.optBoolean("invalidated")||Maintenance.overlaps(x,end))continue;
                if(viewer!=null&&"private".equals(x.optString("knowledgeScope"))){
                    JSONArray observers=array(x,"observedBy");
                    boolean known=false;
                    for(int k=0;k<observers.length();k++)if(viewer.equals(observers.optString(k)))known=true;
                    if(!known||object(x,"knownAt").optInt(viewer)>end)continue;
                }
                String subject=x.optString("subject"),attr=x.optString("attribute");
                if(key.equals("timeline")&&!subject.isEmpty()&&!attr.isEmpty()&&!"corrected".equals(x.optString("status"))
                    &&!states.add(subject+"\n"+attr))continue;
                if(!"active".equals(x.optString("status","active")))continue;
                String text=x.optString("summary",x.optString("text",x.optString("after")));
                if(text.trim().isEmpty())continue;
                String label=key.equals("segments")?"历史摘要":key.equals("facts")?"已确认事实":"当前状态";
                String body="【"+label+" "+subject+" "+attr+"】\n"+text;
                int score=similarity(search,body+x.optString("keywords")+x.optString("aliases"));
                if(key.equals("segments")){
                    if(count++<conf.optInt("recentSegmentCount",8))candidates.add(new Item(64+score,i,body));
                    else if(score>0)relevant.add(new Item(47+score,i,body));
                }else candidates.add(new Item((x.optBoolean("locked")?300:key.equals("timeline")?75:32)+score*2+x.optInt("importance",3)*5,i,body));
            }
        }
        Comparator<Item> order=(a,b)->a.score==b.score?Integer.compare(b.seq,a.seq):Integer.compare(b.score,a.score);
        Collections.sort(relevant,order);
        for(int i=0;i<Math.min(conf.optInt("relevantSegmentCount",10),relevant.size());i++)candidates.add(relevant.get(i));
        Collections.sort(candidates,order);
        StringBuilder out=new StringBuilder();
        for(Item item:candidates){
            if(budget<16)break;
            String body=clip(item.body,budget-2);
            out.append('\n').append(body).append('\n');
            budget-=tokens(body)+2;
        }
        return out.toString();
    }
    static void extract(JSONObject memory,JSONObject result,int start,int end,boolean room){
        for(String key:new String[]{"facts","timeline"}){
            JSONArray input=array(result,key),items=array(memory,key);
            for(int i=0;i<Math.min(input.length(),30);i++){
                JSONObject raw=input.optJSONObject(i);
                if(raw==null)continue;
                String subject=raw.optString("subject").trim(),attribute=raw.optString("attribute").trim();
                String field=key.equals("facts")?"text":"after",value=raw.optString(field).trim();
                if(value.isEmpty()||!(raw.opt(field) instanceof String)||value.length()>2000||
                    (field.equals("after")&&(subject.isEmpty()||attribute.isEmpty())))continue;
                if(room&&!"public".equals(raw.optString("knowledgeScope","public")))continue;
                boolean same=false;
                for(int k=items.length()-1;k>=0;k--){
                    JSONObject old=items.optJSONObject(k);
                    if(old==null||old.optBoolean("invalidated")||!"active".equals(old.optString("status","active")))continue;
                    if(subject.equals(old.optString("subject"))&&attribute.equals(old.optString("attribute"))){
                        if(value.equals(old.optString(field))||old.optBoolean("locked")){same=true;break;}
                        if(key.equals("timeline"))break;
                    }
                }
                if(same)continue;
                items.put(json("id",id(),"subject",subject,"attribute",attribute,field,value,"before",raw.optString("before"),
                    "category",raw.optString("category","重要事件"),"importance",Math.min(5,Math.max(1,raw.optInt("importance",3))),
                    "sourceStartIndex",start,"sourceEndIndex",end,"status","active","createdAt",System.currentTimeMillis()));
            }
            if(items.length()>0)put(memory,key,items);
        }
    }
}
