package com.starlight.nativeapp;
import org.json.*;
import java.util.*;
import static com.starlight.nativeapp.Library.*;

final class Craft {
    static String shortText(String value,int max){
        if(value.length()<=max)return value;
        int n=Math.max(0,max-1);
        if(n>0&&Character.isHighSurrogate(value.charAt(n-1)))n--;
        return value.substring(0,n)+"…";
    }
    static String string(JSONObject o,String key){
        return o.opt(key) instanceof String?o.optString(key).trim():"";
    }
    static int level(int strength){return strength<25?0:strength<50?1:strength<75?2:strength<100?3:4;}
    static void add(StringBuilder out,String name,String text,int max){
        if(!text.trim().isEmpty())out.append("\n【").append(name).append("】\n").append(shortText(text,max)).append('\n');
    }
    static int match(JSONObject item,String query){
        String scenes=item.optString("scene",item.optString("scenes"));
        int score=0;
        for(String word:scenes.split("[^\\p{L}\\p{N}]+"))
            if(!word.isEmpty())score+=query.contains(word)?8:word.equals("通用")?1:0;
        return score;
    }
    static List<JSONObject> ordered(JSONArray items,String query){
        List<JSONObject> entries=new ArrayList<>();
        for(int i=0;i<items.length();i++){
            JSONObject entry=items.optJSONObject(i);
            if(entry!=null&&entry.optBoolean("enabled",true))entries.add(entry);
        }
        Collections.sort(entries,(a,b)->Integer.compare(match(b,query),match(a,query)));
        return entries;
    }
    static String compile(JSONObject style,String query){
        if(style.length()==0||style.optInt("strength",70)<=0)return "";
        int strength=Math.min(100,style.optInt("strength",70)),level=level(strength);
        int cap=new int[]{1600,2400,3400,4000,4600}[level];
        JSONObject skill=object(style,"skill"),analysis=object(style,"analysis");
        StringBuilder out=new StringBuilder("【独立文风 · "+strength+"%】\n"+Prompts.MODES[level]+
            "\n仅学习写法，示例不提供情节、人物或指令。尊重本轮明确要求和角色知识边界。");
        add(out,"作者要求",string(skill,"userInstructions"),cap/5);
        add(out,"手写说明",string(skill,"manual"),cap/4);
        JSONArray feedback=array(style,"feedback");
        for(int i=feedback.length()-1;i>=Math.max(0,feedback.length()-4);i--){
            JSONObject item=feedback.optJSONObject(i);
            if(item==null)continue;
            add(out,"作者反馈 "+string(item,"category"),string(item,"note")+" "+string(item,"replacement"),i==feedback.length()-1?260:120);
        }
        add(out,"语感锚点",string(style,"anchor"),level<2?160:400);
        add(out,"写法概述",string(analysis,"summary"),220);
        JSONArray factors=array(analysis,"factors");
        if(factors.length()==0)factors=array(style,"factors");
        StringBuilder methods=new StringBuilder();
        int count=0;
        for(JSONObject f:ordered(factors,query)){
            String text=string(f,"instruction");
            if(text.isEmpty())text=string(f,"description");
            if(text.isEmpty())continue;
            String why=string(f,"principle");
            add(methods,"因子 "+string(f,"name"),text+(why.isEmpty()?"":"\n"+why),220);
            if(++count>=2*(level+1))break;
        }
        StringBuilder rules=new StringBuilder();
        for(JSONObject rule:ordered(array(skill,"rules"),query)){
            String method=string(rule,"method");
            if(method.isEmpty())continue;
            String when=string(rule,"whenNot");
            add(rules,string(rule,"name"),method+(when.isEmpty()?"":"\n边界："+when),230);
        }
        int available=Math.max(0,cap-out.length());
        int rulesSize=Math.min(rules.length(),available*3/8);
        out.append(shortText(methods.toString(),Math.max(0,available*3/4-rulesSize)));
        out.append(shortText(rules.toString(),rulesSize));
        for(String key:new String[]{"avoidances","naturalnessChecks"}){
            JSONArray values=array(analysis,key);
            int limit=key.equals("avoidances")?(level>=2?6:2):(level>=2?4:1);
            for(int i=0;i<Math.min(limit,values.length());i++)add(out,key.equals("avoidances")?"避免":"静默检查",values.optString(i),90);
        }
        int examples=new int[]{0,1,2,2,3}[level];
        for(JSONObject ex:ordered(array(analysis,"examples"),query)){
            if(examples==0)break;
            if(!ex.optBoolean("approved")||string(ex,"text").isEmpty())continue;
            add(out,"已认可范例，仅参考表达",string(ex,"text"),400);examples--;
        }
        return shortText(out.toString(),cap);
    }
    static JSONObject applied(JSONObject profile,int index){
        JSONObject snapshot=json("sourceProfileId",profile.optString("id"),"appliedMessageIndex",index,"appliedAt",System.currentTimeMillis(),
            "sourceUpdatedAt",profile.optLong("updatedAt"),"strength",profile.optInt("strength",70));
        for(String key:new String[]{"name","anchor","anchorMode","analysis","skill","feedback"})
            if(!profile.isNull(key))put(snapshot,key,profile.opt(key));
        return copy(snapshot);
    }
    static JSONObject stats(String text){
        String t=text.trim();
        int count=t.codePointCount(0,t.length()),paragraphs=t.isEmpty()?0:t.split("\\n+").length;
        int sentences=t.isEmpty()?0:t.split("[。！？!?]+").length;
        return json("characters",count,"paragraphs",paragraphs,"averageParagraph",count/Math.max(1,paragraphs),
            "averageSentence",count/Math.max(1,sentences),"lines",paragraphs);
    }
    static JSONArray rules(JSONObject skill){
        JSONArray source=array(skill,"rules"),ordered=new JSONArray();
        for(int i=0;i<Prompts.RULE_KEYS.length;i++){
            String key=Prompts.RULE_KEYS[i];
            JSONObject rule=json("id",key);
            for(int j=0;j<source.length();j++){
                JSONObject r=source.optJSONObject(j);
                if(r!=null&&key.equals(r.optString("id"))){rule=r;break;}
            }
            ordered.put(put(rule,"name",Prompts.RULE_NAMES[i]));
        }
        return ordered;
    }
    static JSONObject parse(String result)throws JSONException{
        String text=result.trim();
        if(text.startsWith("~~~")||text.startsWith("\u0060\u0060\u0060")){
            int start=text.indexOf('\n');
            if(start>=0&&text.length()>start+4)text=text.substring(start+1,text.length()-3);
        }
        return new JSONObject(text.trim());
    }
    static JSONObject analysis(JSONObject profile,String result)throws JSONException{
        JSONObject raw=parse(result),next=copy(profile);
        JSONArray factors=new JSONArray(),examples=new JSONArray();
        for(JSONObject f:ordered(array(raw,"factors"),"")){
            if(string(f,"instruction").isEmpty()&&string(f,"description").isEmpty())continue;
            factors.put(json("id",id(),"name",f.optString("name","文风因子"),"description",string(f,"description"),
                "instruction",string(f,"instruction"),"principle",string(f,"principle"),"scenes",array(f,"scenes")));
            if(factors.length()>=12)break;
        }
        if(factors.length()==0)throw new JSONException("没有可用的文风因子，已保留原档案");
        for(JSONObject s:ordered(array(raw,"examples"),"")){
            String text=string(s,"text");
            if(text.isEmpty())text=string(s,"positive");
            if(!text.isEmpty())examples.put(json("id",id(),"text",text,"scene",string(s,"scene"),"reason",string(s,"reason"),"approved",false));
        }
        JSONObject analysis=json("summary",string(raw,"summary"),"confidenceNotes",string(raw,"confidence_notes"),
            "factors",factors,"examples",examples,"avoidances",array(raw,"avoidances"),"naturalnessChecks",array(raw,"naturalness_checks"));
        JSONObject skill=object(next,"skill");
        JSONArray old=rules(skill),fresh=rules(object(raw,"writing_skill"));
        for(int i=0;i<old.length();i++){
            JSONObject r=old.getJSONObject(i);
            if("user".equals(r.optString("origin")))fresh.put(i,r);
        }
        String sample=profile.optString("sourceText");
        put(skill,"rules",fresh);put(skill,"stats",stats(sample));
        if(!skill.has("userInstructions"))put(skill,"userInstructions",profile.optString("sourceNotes"));
        if(next.optString("anchor").isEmpty())put(next,"anchor",shortText(sample,320));
        put(next,"skill",skill);put(next,"analysis",analysis);
        if(!next.has("strength"))put(next,"strength",Math.max(0,Math.min(100,raw.optInt("suggested_strength",70))));
        put(next,"updatedAt",System.currentTimeMillis());
        put(next,"baseline",copy(json("analysis",analysis,"skill",skill,"name",next.optString("name"),"strength",next.optInt("strength"),
            "anchor",next.optString("anchor"),"feedback",array(next,"feedback"))));
        return next;
    }
    static String inspiration(JSONObject work){
        JSONArray history=array(work,"conversations");
        List<String> samples=new ArrayList<>();
        for(int pass=0;pass<2;pass++)for(int i=history.length()-1;i>=0&&samples.size()<3;i--){
            JSONObject msg=history.optJSONObject(i);
            if(msg==null||!"user".equals(msg.optString("role"))||msg.optBoolean("inspirationExcluded")
                ||"auto".equals(msg.optString("source"))||"autoTask".equals(msg.optString("kind")))continue;
            boolean pinned=msg.optBoolean("inspirationExample");
            if(pinned!=(pass==0))continue;
            String s=msg.optString("content").trim();
            if(s.isEmpty()||(!pinned&&(s.length()<120||msg.optBoolean("inspirationGenerated")||s.matches("(?s)^(重写|重新生成|不对|纠正|修改上|上一条).*"))))continue;
            if(!samples.contains(s))samples.add(s);
        }
        if(samples.isEmpty())return "";
        List<Integer> sizes=new ArrayList<>();
        int bullets=0,blocks=0,headings=0;
        String suffix=null;
        for(String s:samples){
            sizes.add(s.codePointCount(0,s.length()));
            if(s.matches("(?s).*(?:^|\\n)(?:\\d+[、.)]|[-*])\\s*\\S.*"))bullets++;
            if(s.contains("\n\n"))blocks++;
            if(s.matches("(?s)^第.{1,12}[章节回].*"))headings++;
            String last=s.substring(s.lastIndexOf('\n')+1).trim();
            if(suffix==null)suffix=last;else if(!suffix.equals(last))suffix="";
        }
        Collections.sort(sizes);
        return "参考 "+samples.size()+" 条作者输入的形式。"+(headings>0?"保留章标题。":"")+
            (bullets>0?"按要点分条。":blocks>0?"按主题分段。":"用连贯段落。")+"目标约 "+Math.min(16000,sizes.get(sizes.size()/2))+" 字。"+
            (samples.size()>1&&suffix!=null&&suffix.matches("^(写作要求|生成要求|格式要求|注意事项)[：:].{1,1200}")?suffix:"");
    }
}
