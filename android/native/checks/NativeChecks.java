package com.starlight.nativeapp;

import org.json.*;
import java.io.IOException;
import static com.starlight.nativeapp.Library.*;

public final class NativeChecks {
    static void check(boolean ok,String name){
        if(!ok)throw new AssertionError(name);
        System.out.println("PASS "+name);
    }
    static JSONArray list(Object... values){
        JSONArray items=new JSONArray();
        for(Object value:values)items.put(value);
        return items;
    }
    static JSONObject entry(String text){
        return json("fields",list(json("label","name","value",text)));
    }
    public static void main(String[] args)throws Exception{
        JSONObject a=json("id","A","name","Alice","privateGoal","ownGoal");
        JSONObject b=json("id","B","name","Bob","privateGoal","secretGoal","publicProfile","publicInfo");
        JSONObject book=json("initialEntries",list(entry("world123"),
            entry("conditional").put("activationMode","keywords").put("keywords",list("open")),
            entry("secretEntry").put("knowledgeScope","private").put("characterIds",list("B"))),
            "progressEntries",list(entry("event42"),entry("inactiveEntry").put("enabled",false)));
        JSONObject memory=json("core","core123","facts",list(json("text","fact123"),json("text","expiredFact","status","expired"),
            json("text","secretFact","knowledgeScope","private","observedBy",list("B")),
            json("text","futureFact","knowledgeScope","private","observedBy",list("A"),"knownAt",json("A",5))));
        JSONObject work=json("participants",list(a,b),"sharedMemory",memory,"memory",memory,"worldBook",book,
            "characters",list(entry("storyCharacter")),"characterMemories",json("A",json("core","ownMemory"),"B",json("core","secretMemory")),
            "styleInfluence",json("analysis",json("factors",list(json("instruction","style42")))));
        String room=Generation.instructions(work,json(),true,a,"",1);
        for(String s:new String[]{"world123","event42","ownGoal","core123","ownMemory","publicInfo","fact123","style42"})
            check(room.contains(s),"room uses "+s);
        for(String s:new String[]{"secret","expiredFact","futureFact","inactiveEntry","conditional"})
            check(!room.contains(s),"room excludes "+s);
        String story=Generation.instructions(work,json(),false,json(),"open");
        for(String s:new String[]{"storyCharacter","secretEntry","core123","world123","conditional","style42","event42"})
            check(story.contains(s),"story uses "+s);
        JSONArray turns=list(json("role","user","content","hello"),json("role","assistant","content","reply"));
        JSONObject google=Generation.request("gemini-3.5-flash-lite",story,turns,4096,false);
        check(google.has("systemInstruction") && google.getJSONArray("contents").getJSONObject(1).getString("role").equals("model"),"Gemini native roles");
        check(Generation.request("deepseek-flash",story,turns,4096,false).getJSONArray("messages").length()==3,"DeepSeek turns");
        Generation g=new Generation();
        g.accept(json("candidates",list(json("content",json("parts",list(json("text","hidden","thought",true),json("text","hello")))))),true);
        g.accept(json("candidates",list(json("finishReason","PROHIBITED_CONTENT"))),true);
        try{g.checkFinish();throw new AssertionError();}catch(IOException e){check(e.getMessage().contains("PROHIBITED_CONTENT") && g.text().equals("hello"),"preserve interrupted stream");}
        try{g.accept(json("error",json("code",503,"status","UNAVAILABLE","message","busy")),true);throw new AssertionError();}
        catch(IOException e){check(e.getMessage().contains("503 UNAVAILABLE busy"),"embedded 503");}
        Generation complete=new Generation();
        complete.accept(json("candidates",list(json("content",json("parts",list(json("text","ok"))),"finishReason","STOP"))),true);
        complete.checkFinish();
        check("ok".equals(complete.text()),"Gemini stop");
        Generation ds=new Generation();
        ds.accept(json("choices",list(json("delta",json("content","yes"),"finish_reason","stop"))),false);
        ds.checkFinish();
        check(ds.text().equals("yes"),"DeepSeek stop");
        put(work,"conversations",turns);
        JSONObject snapshot=snapshot(work,STORY,1);
        turns.getJSONObject(1).put("content","later");
        check(snapshot.getJSONArray("conversations").isNull(0)&&snapshot.toString().contains("reply"),"immutable incremental write");
        JSONObject secrets=json("apiKeys",json("x","secret"),"agents",list(json("apiKey","secret")));
        stripSecrets(secrets);
        check(!secrets.toString().contains("secret"),"nested keys removed");
        JSONObject pair=json("roomType","double","customStateEnabled",true,"customStateSettings",
            json("name","focus","definition","test","initialValue",98,"interval",2,"points",3));
        JSONObject m=json("id","one","turnId","t");
        RoomState.update(pair,m,null);
        check(RoomState.current(pair).optInt("value")==98,"custom interval");
        RoomState.update(pair,m,null);
        check(RoomState.current(pair).optInt("value")==100,"custom cap");
        RoomState.undo(pair,m);
        check(RoomState.current(pair).optInt("value")==98,"custom undo");
        JSONObject settings=json("storyGlobalPrompt","myGlobal","storyNaturalStylePrompt","myNatural");
        String rules=Generation.instructions(work,settings,false,json(),"");
        check(rules.contains("myGlobal")&&rules.contains("myNatural")&&rules.contains(Prompts.RULES),"legacy global and default rules");
        put(settings,"storyMemorySettings",json("naturalStyle",false,"enabled",false));
        rules=Generation.instructions(work,settings,false,json(),"");
        check(!rules.contains("myNatural")&&!rules.contains("core123"),"legacy switches");
        check(room.contains(Prompts.ROOM_RULES)&&room.contains(Prompts.ROOM_STYLE),"legacy room prompts");
        JSONObject requestLine=json("id","u","turnId","t","role","user","content","我归还了钥匙");
        JSONObject response=json("id","a","turnId","t","role","assistant","content","收到了","speakerId","A");
        put(pair,"messages",list(requestLine,response));
        put(pair,"autoJudge",true);put(pair,"autoSummary",true);put(pair,"summaryInterval",2);
        put(pair,"relationshipEvents",list(json("id","event","description","gate","thresholds",json("trust",2,"customState",99))));
        Maintenance plan=new Maintenance(pair,json(),true,a);
        check(plan.judge&&plan.summarize,"schedule after reply");
        plan.apply(pair,json("summary","confirmed","kind","action","quote","归还了钥匙","trust",20,"stateDelta",2).toString());
        check(Maintenance.events(pair,"A").contains("gate"),"combined relationship and state threshold");
        check(object(object(object(pair,"experience"),"relations"),"A").optInt("trust")==2,"score capped");
        check(!new Maintenance(pair,json(),true,a).summarize,"no repeated summary");
        Maintenance.invalidate(pair,true,1,response);
        check(Maintenance.events(pair,"A").isEmpty()&&RoomState.current(pair).optInt("value")==98,"undo linked state");
        check(object(pair,"sharedMemory").optInt("summarizedUntil")==0,"reset invalidated summary");
        plan.judge=true;plan.summarize=false;
        plan.apply(pair,json("kind","action","quote","不存在","trust",2).toString());
        check(object(object(object(pair,"experience"),"relations"),"A").optInt("trust")==0,"reject invented evidence");
        JSONObject scene=json("place","newPlace","time","newTime","summary","newScene","objects","newObject",
            "pending","newTask","presentIds",list("A"));
        put(work,"experience",json("scene",scene));put(work,"scenePrompt","oldPlace");
        String actual=Generation.instructions(work,json(),true,a,"");
        check(actual.contains("newPlace")&&actual.contains("newTime")&&actual.contains("newScene")&&
            actual.contains("newObject")&&actual.contains("newTask")&&!actual.contains("oldPlace"),"current room scene overrides opening");
        check(!actual.contains("publicInfo")&&Generation.present(work,a)&&!Generation.present(work,b),"member presence");
        JSONObject style=object(work,"styleInfluence"),analysis=object(style,"analysis");
        put(analysis,"examples",list(json("text","goodSample","approved",true),json("text","pendingSample")));
        put(analysis,"avoidances",list("avoidThis"));put(analysis,"naturalnessChecks",list("checkThis"));
        put(style,"feedback",list(json("note","authorNote","replacement","betterLine")));
        String writing=Generation.instructions(work,json(),false,json(),"");
        for(String s:new String[]{"goodSample","avoidThis","checkThis","authorNote","betterLine"})
            check(writing.contains(s),"imported style "+s);
        check(!writing.contains("pendingSample"),"exclude unapproved sample");
        put(style,"strength",0);
        check(!Generation.instructions(work,json(),false,json(),"").contains("goodSample"),"zero strength");
        JSONObject previous=json("id","r","role","assistant","content","old reply");
        JSONArray history=list(json("role","user","content","question"),previous);
        JSONObject oldMemory=json("core","oldCore","summarizedUntil",2,
            "segments",list(json("summary","oldSegment","startIndex",0,"endIndex",2)),
            "timeline",list(json("after","oldEvent","sourceEndIndex",2)),
            "facts",list(json("text","oldFact","sourceStartIndex",1),json("text","permanent")));
        JSONObject imported=json("messages",history,"sharedMemory",copy(oldMemory),
            "characterMemories",json("A",copy(oldMemory)),"worldBook",json("progressEntries",
            list(entry("oldProgress").put("sourceEndIndex",1),entry("manualProgress"))));
        JSONObject preview=snapshot(imported,ROOM,Integer.MAX_VALUE);
        Maintenance.invalidate(preview,true,1,previous);
        String fresh=Generation.instructions(preview,json(),true,a,"",1);
        for(String s:new String[]{"oldSegment","oldEvent","oldFact","oldCore","oldProgress"})
            check(!fresh.contains(s),"regenerate excludes "+s);
        check(fresh.contains("permanent")&&fresh.contains("manualProgress"),"keep independent memory");
        check(Generation.instructions(imported,json(),true,a,"").contains("oldProgress")&&
            !object(imported,"sharedMemory").has("coreNeedsReview"),"failed regeneration leaves original intact");
        String before=Generation.query(history,2,"draft");
        history.put(json("role","user","content","draft"));
        check(before.equals(Generation.query(history,3,"").trim()),"preview and generation keyword match");
    }
}
