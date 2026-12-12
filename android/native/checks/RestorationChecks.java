package com.starlight.nativeapp;

import org.json.*;
import static com.starlight.nativeapp.Library.*;
import static com.starlight.nativeapp.NativeChecks.*;

final class RestorationChecks {
    public static void main(String[] args)throws Exception{
        JSONArray history=new JSONArray();
        for(int i=0;i<10;i++)history.put(json("id","m"+i,"role",i%2==0?"user":"assistant","content","内容".repeat(100)));
        JSONObject conf=json("recentTokenBudget",100,"minChunkTokens",150,"maxChunkTokens",500);
        check(Recall.tokens("中文abc")==8,"CJK estimate");
        check(Recall.chunk(history,0,conf,false)==2,"one full pair per chunk");
        check(Recall.chunk(history,6,conf,false)==6,"protect four latest turns");
        check(Recall.chunk(history,0,json(),false)==0,"no token summarization below budget");
        check(Recall.chunk(history,0,json("recentTokenBudget",100,"maxChunkTokens",100,"minChunkTokens",100),false)==2,"oversize turn stays together");
        for(int i=0;i<10;i++)put(history.getJSONObject(i),"turnId",i<3?"first":i<6?"second":"third");
        check(Recall.chunk(history,0,conf,true)==3,"group turn stays together");
        check(Recall.roomChunk(history,0,json("liveContextTokenBudget",700,"maxChunkTokens",500))==3,"room overflow splits on full turn");
        check(Recall.liveStart(history,10,json("nativeDepth",2),json(),true)==6,"live conversation keeps the latest turn intact");
        check(Recall.liveStart(history,10,json(),json("summarizedUntil",4),false)==4,"skip already summarized history");
        JSONObject work=json("conversations",history,"autoSummary",true,"useTokenChunks",true);
        Maintenance m=new Maintenance(work,conf,false,json());
        check(m.summarize&&m.end==2,"token scheduler");
        JSONObject summary=json("summary","folded","facts",list(json("subject","A","text","blueStone","importance",8)),
            "timeline",list(json("subject","B","attribute","location","after","northGate")));
        m.apply(work,summary.toString());
        JSONObject memory=object(work,"memory");
        String text=Recall.context(memory,conf,"Gate",null,10,400);
        check(text.contains("northGate")&&text.contains("blueStone")&&text.contains("folded"),"structured summary recall");
        check(memory.optInt("summarizedUntil")==2,"cursor committed");
        Maintenance.invalidate(work,false,1,history.getJSONObject(1));
        check(Recall.context(memory,conf,"Gate",null,10,400).isEmpty(),"derived memory retracted");
        check(memory.optInt("summarizedUntil")==0,"cursor rolled back");
        JSONArray old=list(json("summary","藏宝图记录在古井深处"));
        for(int i=0;i<150;i++)old.put(json("summary","下雨"+i));
        String found=Recall.context(json("segments",old),json("recentSegmentCount",1,"relevantSegmentCount",1),"古井",null,20,90);
        check(found.contains("藏宝图")&&found.contains("下雨149")&&!found.contains("下雨148"),"retrieve beyond last 80");
        check(Recall.tokens(found)<=90,"recall budget");
        JSONObject actor=json("id","a","relationshipPolicy",json("scoring",json("mode","custom","limits",json("trust",json("gain",6,"loss",2)))));
        JSONObject source=json("role","user","id","source","content","取回包裹","turnId","t");
        JSONObject reply=json("role","assistant","id","reply","content","收到包裹","turnId","t","speakerId","a");
        JSONObject room=json("roomType","double","customStateEnabled",true,"participants",list(actor),"autoJudge",true,
            "customStateSettings",json("name","focus","definition","concentration","initialValue",100,
            "peak",json("reaction","done","conditions",list("取回","确认"),"fallback",28)),"messages",list(source,reply));
        JSONObject judge=json("quote","取回包裹","trust",20,"peakOutcome",json("completed",true,"conditions",list(
            json("id",1,"sourceId","source","quote","取回"),json("id",2,"sourceId","reply","quote","收到"))));
        Maintenance plan=new Maintenance(room,json(),true,actor);
        JSONObject fake=copy(judge);
        fake.getJSONObject("peakOutcome").getJSONArray("conditions").getJSONObject(1).put("quote","untrue");
        RoomState.checkPeak(room,source,reply,fake);
        check(RoomState.current(room).optInt("value")==100,"peak requires every quote");
        plan.apply(room,judge.toString());
        check(RoomState.current(room).optInt("value")==28,"configured fallback");
        check(room.getJSONObject("experience").getJSONObject("relations").getJSONObject("a").getInt("trust")==6,"custom score cap");
        Maintenance.invalidate(room,true,1,reply);
        check(RoomState.current(room).optInt("value")==100,"restore pending peak");
        put(room,"autoSummary",true);put(room,"autoJudge",false);put(room,"summaryInterval",2);
        Maintenance personal=new Maintenance(room,json(),true,actor);
        personal.apply(room,json("summary","shared","personal",list(
            json("id","a","quote","收到","summary","privateA"),json("id","b","quote","收到","summary","falseB"))).toString());
        check(Generation.instructions(room,json(),true,actor,"").contains("privateA"),"verified speaker memory");
        check(!Generation.instructions(room,json(),true,json("id","b"),"").contains("privateA")&&
            !object(room,"characterMemories").has("b"),"reject wrong speaker attribution");
        JSONObject raw=json("summary","style-summary","factors",list(json("name","tempo","instruction","shortBeats")),
            "examples",list(json("text","notApproved","approved",true)),"writing_skill",json("rules",list(json("id","dialogue","method","modelRule"))));
        JSONObject profile=json("id","P","skill",json("rules",list(json("id","dialogue","method","authorRule","origin","user"))),
            "sourceText","first paragraph\nsecond paragraph");
        JSONObject updated=Craft.analysis(profile,raw.toString());
        String prompt=Craft.compile(updated,"");
        check(prompt.contains("shortBeats")&&prompt.contains("authorRule")&&!prompt.contains("modelRule"),"keep author controls");
        check(!prompt.contains("notApproved"),"model cannot approve examples");
        check(array(object(updated,"skill"),"rules").length()==10,"ten writing dimensions");
        JSONObject applied=Craft.applied(updated,0);
        updated.getJSONObject("analysis").getJSONArray("factors").getJSONObject(0).put("instruction","changed");
        check(Craft.compile(applied,"").contains("shortBeats")&&!applied.has("sourceText"),"isolated applied snapshot");
        check(!Craft.compile(updated,"").contains("shortBeats"),"separate workshop");
        check(Craft.compile(put(updated,"strength",0),"").isEmpty(),"disable style");
        JSONArray many=new JSONArray();
        for(int i=0;i<12;i++)many.put(json("name","f"+i,"instruction","rhythm".repeat(80),"scenes",list(i==11?"舞会":"家里")));
        JSONObject featured=json("strength",10,"analysis",json("factors",many));
        String small=Craft.compile(featured,"舞会");
        check(small.contains("因子 f11")&&!small.contains("因子 f1】")&&small.length()<=1600,"low strength prioritizes scene match");
        check(Craft.compile(put(featured,"strength",100),"舞会").length()<=4600,"maximum style budget");
        check(Craft.inspiration(json("conversations",list(json("role","user","content","ignored".repeat(100),"inspirationExcluded",true)))).isEmpty(),"inspiration opt out");
        check(Craft.inspiration(json("conversations",list(json("role","user","content","第七章 夜","inspirationExample",true)))).contains("章标题"),"pinned author example");
    }
}
