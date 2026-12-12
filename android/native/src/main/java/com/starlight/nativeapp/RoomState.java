package com.starlight.nativeapp;

import org.json.JSONArray;
import org.json.JSONObject;
import static com.starlight.nativeapp.Library.*;

final class RoomState {
    private RoomState() {}

    static boolean active(JSONObject work){
        JSONObject config=object(work,"customStateSettings");
        return work.optBoolean("customStateEnabled") && "double".equals(work.optString("roomType"))
            && !config.optString("name").trim().isEmpty() && !config.optString("definition").trim().isEmpty();
    }

    static JSONObject current(JSONObject work){
        JSONObject config=object(work,"customStateSettings");
        JSONObject state=object(object(work,"experience"),"customState");
        if(config.optString("definition").equals(state.optString("definition")) && state.has("value"))return state;
        int value=config.optInt("initialValue",0);
        return json("definition",config.optString("definition"),"baseline",value,"value",value,"records",new JSONArray());
    }

    static String prompt(JSONObject work){
        if(!active(work))return "";
        JSONObject config=object(work,"customStateSettings");
        int value=current(work).optInt("value");
        String description=config.optString("name")+" "+value+"/100\n"+config.optString("definition");
        if(value>=100||statePending(work))description+="\n"+peakPlan(work).optString("reaction");
        else if(value>=config.optInt("nearAt",80))description+="\n"+config.optString("near");
        return description;
    }

    static boolean statePending(JSONObject work){
        if(!active(work))return false;
        JSONObject state=current(work);
        return state.optInt("value")>=100||state.optJSONObject("peak")!=null;
    }
    static JSONObject peakPlan(JSONObject work){
        JSONObject config=object(work,"customStateSettings");
        JSONObject saved=object(current(work),"peak").optJSONObject("plan");
        if(saved!=null)return saved;
        JSONObject plan=copy(object(config,"peak"));
        return put(plan,"fallback",rule(work,config).optInt("fallback",plan.optInt("fallback",40)));
    }
    static void checkPeak(JSONObject work,JSONObject source,JSONObject reply,JSONObject result){
        if(!statePending(work))return;
        JSONObject plan=peakPlan(work),out=object(result,"peakOutcome");
        JSONArray conditions=array(plan,"conditions"),evidence=array(out,"conditions");
        if(conditions.length()==0||!out.optBoolean("completed")||conditions.length()!=evidence.length())return;
        boolean[] seen=new boolean[conditions.length()];
        for(int i=0;i<evidence.length();i++){
            JSONObject ref=evidence.optJSONObject(i);
            if(ref==null)return;
            int index=ref.optInt("id")-1;
            String quote=ref.optString("quote").trim(),id=ref.optString("sourceId");
            if(index<0||index>=seen.length||seen[index]||quote.isEmpty()||id.isEmpty())return;
            if(!(source!=null&&id.equals(source.optString("id"))&&source.optString("content").contains(quote))
                &&!(id.equals(reply.optString("id"))&&reply.optString("content").contains(quote)))return;
            seen[index]=true;
        }
        JSONObject state=current(work),experience=object(work,"experience");
        JSONArray records=array(state,"records");
        int after=Math.min(99,Math.max(0,plan.optInt("fallback",40)));
        JSONObject entry=json("kind","peak","turnId",reply.optString("turnId"),"nativeJudge",reply.optString("id"),
            "before",state.optInt("value"),"after",after,"value",after,"completed",true,"reason",out.optString("reason"),
            "sources",evidence,"episode",object(state,"peak").optString("id",reply.optString("turnId")));
        if(state.has("peak"))put(entry,"previousPeak",state.opt("peak"));
        state.remove("peak");put(state,"records",records.put(entry));put(state,"value",after);
        put(work,"experience",put(experience,"customState",state));
    }
    static void transition(JSONObject work,JSONObject state,JSONObject record){
        JSONObject config=object(work,"customStateSettings");
        if(state.optJSONObject("peak")!=null)put(record,"previousPeak",state.opt("peak"));
        if(state.optInt("value")>=100&&state.optJSONObject("peak")==null){
            JSONObject plan=peakPlan(work);
            if(array(plan,"conditions").length()>0)put(state,"peak",json("id",record.optString("turnId",id()),"plan",plan));
        }
        if(state.optInt("value")<config.optInt("nearAt",80))state.remove("peak");
    }
    static void reverse(JSONObject state,JSONObject record){
        put(state,"value",record.optInt("before"));
        if(record.has("previousPeak"))put(state,"peak",record.opt("previousPeak"));else state.remove("peak");
    }

    private static JSONObject rule(JSONObject work,JSONObject config) {
        JSONObject member=array(work,"participants").optJSONObject(0);
        if(member==null)return config;
        JSONObject relation=object(object(object(work,"experience"),"relations"),member.optString("id"));
        JSONArray rules=array(config,"rules");
        for(int i=0;i<rules.length();i++){
            JSONObject rule=rules.optJSONObject(i);
            if(rule==null)continue;
            JSONObject thresholds=object(rule,"thresholds");
            boolean matches=thresholds.length()>0;
            for(String key:keys(thresholds)){
                boolean known=false;
                JSONArray dimensions=array(relation,"knownDimensions");
                for(int j=0;j<dimensions.length();j++)if(key.equals(dimensions.optString(j)))known=true;
                if(!known || relation.optInt(key)<thresholds.optInt(key))matches=false;
            }
            if(matches)return rule;
        }
        return config;
    }

    static void update(JSONObject work,JSONObject message,Integer manual){
        if(!active(work))return;
        JSONObject config=object(work,"customStateSettings"),state=current(work);
        JSONArray records=array(state,"records");
        int value=state.optInt("value"),remainder=state.optInt("remainder");
        JSONObject record=json("before",value,"previousRemainder",remainder);
        if(manual!=null){
            put(record,"kind","author");put(record,"value",manual);value=manual;
        }else{
            JSONObject rule=rule(work,config);
            int interval=Math.max(1,rule.optInt("interval",config.optInt("interval",10)));
            int points=rule.optInt("points",config.optInt("points",1));
            value=Math.min(100,value+(++remainder/interval)*points);
            remainder%=interval;
            put(record,"kind","message");put(record,"turnId",message.optString("turnId"));
            put(record,"nativeId",message.optString("id"));put(record,"interval",interval);put(record,"points",points);
        }
        put(state,"records",records.put(put(record,"after",value)));
        put(state,"value",value);put(state,"remainder",remainder);
        transition(work,state,record);
        JSONObject experience=object(work,"experience");
        put(work,"experience",put(experience,"customState",state));
    }

    static void undo(JSONObject work,JSONObject message){
        JSONObject state=current(work);
        JSONArray records=array(state,"records");
        JSONObject record=records.optJSONObject(records.length()-1);
        if(record==null || !record.has("nativeId") || !record.optString("nativeId").equals(message.optString("id")))return;
        reverse(state,record);
        put(state,"remainder",record.optInt("previousRemainder"));
        records.remove(records.length()-1);
    }
}
