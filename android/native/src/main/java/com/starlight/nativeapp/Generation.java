package com.starlight.nativeapp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import static com.starlight.nativeapp.Library.*;

final class Generation {
    static final String[] MODELS = {"deepseek-flash","deepseek-v4-pro","gemini-3.5-flash-lite","gemini-3.8-flash"};
    static String provider(String model) { return model.startsWith("gemini-") ? "gemini" : "deepseek"; }
    private volatile HttpURLConnection connection;
    private volatile boolean stopped;
    private final StringBuilder output = new StringBuilder();
    private String reason = "";
    private String responseId = "";
    private String finishMessage = "";

    interface Stream { void update(String text); }

    void cancel() {
        stopped = true;
        HttpURLConnection active = connection;
        if (active != null) new Thread(active::disconnect).start();
    }
    boolean cancelled() { return stopped; }
    String text() { return output.toString(); }

    private static void section(StringBuilder target, String label, String text) {
        if (!text.trim().isEmpty()) target.append("\n【").append(label).append("】\n").append(text).append('\n');
    }

    static String fields(JSONObject item) {
        StringBuilder result = new StringBuilder();
        JSONArray fields = array(item,"fields");
        for (int i=0; i<fields.length(); i++) {
            JSONObject field = fields.optJSONObject(i);
            if (field != null && !field.optString("value").isEmpty())
                result.append(field.optString("label")).append("：").append(field.optString("value")).append('\n');
        }
        return result.toString().trim();
    }

    private static boolean contains(JSONArray values, String text, boolean substring) {
        for (int i=0; i<values.length(); i++) {
            String s = values.optString(i);
            if (!s.isEmpty() && (substring ? text.toLowerCase(Locale.ROOT).contains(s.toLowerCase(Locale.ROOT)) : s.equals(text))) return true;
        }
        return false;
    }

    static boolean present(JSONObject work,JSONObject member){
        JSONObject scene=object(object(work,"experience"),"scene");
        return member!=null && member.optBoolean("enabled",true) &&
            (scene.optJSONArray("presentIds")==null || contains(array(scene,"presentIds"),member.optString("id"),false));
    }

    static String query(JSONArray messages,int end,String draft){
        StringBuilder text=new StringBuilder();
        for(int i=Math.max(0,end-(draft.trim().isEmpty()?6:5));i<end;i++){
            JSONObject m=messages.optJSONObject(i);
            if(m!=null && !"control".equals(m.optString("kind"))&&!"intimacy-node".equals(m.optString("kind")))
                text.append(m.optString("content")).append('\n');
        }
        return text.append(draft.trim()).toString();
    }

    static String instructions(JSONObject work, JSONObject settings, boolean room, JSONObject actor, String query) {
        return instructions(work,settings,room,actor,query,array(work,room?"messages":"conversations").length());
    }

    static String instructions(JSONObject work, JSONObject settings, boolean room, JSONObject actor, String query,int end) {
        StringBuilder prompt = new StringBuilder();
        if (room) {
            section(prompt,"房间模式固定规则",Prompts.ROOM_RULES);
            if(!Prompts.ROOM_RULES.equals(work.optString("basePrompt")))section(prompt,"本房间底层规则",work.optString("basePrompt"));
            JSONObject scene=object(object(work,"experience"),"scene");
            section(prompt,"当前场景",scene.optString("summary").trim().isEmpty()?work.optString("scenePrompt"):scene.optString("summary"));
            section(prompt,"时间",scene.optString("time"));
            section(prompt,"地点",scene.optString("place"));
            section(prompt,"物件",scene.optString("objects"));
            section(prompt,"未完成事项",scene.optString("pending"));
            section(prompt,"当前自定义状态",RoomState.prompt(work));
            section(prompt,"已满足条件的关系节点",Maintenance.events(work,actor.optString("id")));
            for (String key : new String[]{"name","personaPrompt","appearance","speakingStyle","knowledgeBoundary",
                    "privateGoal","currentState","relationships","dialogueExamples","growthNotes"})
                section(prompt,key,actor.optString(key));
            section(prompt,"关系状态",object(object(work,"experience"),"relations").optString(actor.optString("id")));
            JSONObject policy=object(actor,"relationshipPolicy");
            if(policy.optBoolean("enabled",true)){
                for(String key:new String[]{"baseline","preferences","boundaries","conditions"})
                    section(prompt,"关系规则 "+key,policy.optString(key));
            }
            JSONArray members = array(work,"participants");
            for (int i=0;i<members.length();i++) {
                JSONObject member = members.optJSONObject(i);
                if (present(work,member))
                    section(prompt,"在场人物",member.optString("name")+" "+member.optString("publicProfile"));
            }
        } else {
            section(prompt,"剧情模式固定规则",work.optString("storyRules").trim().isEmpty()?Prompts.RULES:work.optString("storyRules"));
            if(work.optString("currentScene").isEmpty())section(prompt,"开场",work.optString("openingScene"));
            section(prompt,"当前场景",work.optString("currentScene"));
            section(prompt,"人物设定",work.optString("characterPrompt"));
            JSONArray characters = array(work,"characters");
            for (int i=0;i<characters.length();i++) {
                JSONObject character = characters.optJSONObject(i);
                if (character != null && character.optBoolean("enabled",true)) section(prompt,character.optString("name","角色"),fields(character));
            }
        }
        section(prompt,"用户身份",work.optString("userPersona"));
        section(prompt,"其他说明",work.optString("otherInfo"));
        if (work.optBoolean("styleEnabled",true)) {
            String fallback=room?Prompts.ROOM_STYLE:Prompts.STORY_STYLE;
            String style=work.optString("stylePrompt").trim();
            if(object(work,"styleInfluence").optInt("strength",0)<50 || (!style.isEmpty()&&!style.equals(fallback)))
                section(prompt,"文风",style.isEmpty()?fallback:style);
            section(prompt,"范例，仅供写法参考",work.optString("styleExamples"));
            String guide=Craft.compile(object(work,"styleInfluence"),query);
            if(!guide.isEmpty())prompt.append('\n').append(guide);
        }
        JSONObject config=object(settings,room?"roomMemorySettings":"storyMemorySettings");
        if(!room){
            String global=settings.optString("storyGlobalPrompt",Prompts.GLOBAL);
            prompt=new StringBuilder(Prompts.system(global.trim().isEmpty()?"尊重用户要求，保持诚实、连贯并避免捏造。":global,prompt.toString()));
            if(config.optBoolean("naturalStyle",true)){
                String guide=settings.optString("storyNaturalStylePrompt",Prompts.STYLE);
                if(!guide.trim().isEmpty())prompt.append("\n\n").append(guide);
            }
            prompt.append("\n已证实的成长、关系变化与当前有效状态高于早期的静态描述；失效记录只提供来历，不恢复为当前状态。未提供的事件不能自行补写。");
        }
        JSONObject book = object(work,"worldBook");
        if (array(book,"initialEntries").length()==0) section(prompt,"世界观",work.optString("worldPrompt"));
        for (String key : new String[]{"initialEntries","progressEntries"}) {
            JSONArray entries = array(book,key);
            for (int i=0;i<entries.length();i++) {
                JSONObject entry = entries.optJSONObject(i);
                if (entry == null || !entry.optBoolean("enabled",true) || !"active".equals(entry.optString("status","active"))) continue;
                if(!entry.isNull("sourceEndIndex")&&entry.optInt("sourceEndIndex")>=end)continue;
                if (room && !"public".equals(entry.optString("knowledgeScope","public")) &&
                        !contains(array(entry,"characterIds"),actor.optString("id"),false)) continue;
                if ("keywords".equals(entry.optString("activationMode")) && !contains(array(entry,"keywords"),query,true)) continue;
                section(prompt,key.equals("initialEntries")?"世界书":"已确认进展",fields(entry));
            }
        }
        if (room) {
            if(config.optBoolean("enabled",true)){
                int budget=config.optInt("memoryContextTokenBudget",36000);
                String personal=Recall.context(object(object(work,"characterMemories"),actor.optString("id")),config,query,actor.optString("id"),end,budget/2);
                String shared=Recall.context(object(work,"sharedMemory"),config,query,actor.optString("id"),end,budget-Recall.tokens(personal));
                section(prompt,"房间公共记忆",shared);
                section(prompt,"当前角色独立记忆",personal);
            }
            section(prompt,"本轮规则","只扮演"+actor.optString("name")+"，直接写出该人物的对白和必要动作。不得代写他人或透露角色不知道的信息。");
        } else {
            section(prompt,"长期记忆，仅作为已发生事实参考",Recall.context(object(work,"memory"),config,query,null,end,config.optInt("memoryContextTokenBudget",36000)));
            section(prompt,"本轮规则","依照设定、历史与当前要求续写连贯完整的小说正文，不解释创作过程。");
        }
        return prompt.toString();
    }

    private static JSONObject part(String text) {
        return json("parts",new JSONArray().put(json("text",text)));
    }

    static JSONObject request(String model, String system, JSONArray messages, int limit, boolean deep) throws JSONException {
        boolean google = "gemini".equals(provider(model));
        JSONArray turns = new JSONArray();
        if (!google) turns.put(json("role","system","content",system));
        for (int i=0;i<messages.length();i++) {
            JSONObject message = messages.getJSONObject(i);
            String text = message.getString("content");
            if (text.trim().isEmpty()) continue;
            boolean assistant = "assistant".equals(message.getString("role"));
            turns.put(google ? part(text).put("role",assistant?"model":"user")
                    : json("role",assistant?"assistant":"user","content",text));
        }
        if (google) return json("systemInstruction",part(system),"contents",turns,
                "generationConfig",json("maxOutputTokens",Math.min(limit,65536),
                    "thinkingConfig",json("thinkingLevel",deep?"HIGH":"LOW")));
        return json("model",model,"messages",turns,"max_tokens",limit,"stream",true,
                "thinking",json("type",deep?"enabled":"disabled"),"temperature",0.72);
    }

    void accept(JSONObject event, boolean google) throws JSONException, IOException {
        responseId = event.optString("responseId",event.optString("id",responseId));
        JSONObject error = event.optJSONObject("error");
        if (error != null) throw new IOException(error.optString("code")+" "+error.optString("status")+" "+error.optString("message"));
        if (google) {
            JSONObject feedback = object(event,"promptFeedback");
            if (feedback.has("blockReason")) {
                reason = feedback.optString("blockReason");
                finishMessage = feedback.optString("blockReasonMessage");
            }
            JSONObject choice = array(event,"candidates").optJSONObject(0);
            if (choice == null) return;
            JSONArray parts = array(object(choice,"content"),"parts");
            for (int i=0;i<parts.length();i++) {
                JSONObject item = parts.getJSONObject(i);
                if (!item.optBoolean("thought")) output.append(item.optString("text"));
            }
            if (!choice.isNull("finishReason")) reason = choice.getString("finishReason");
            finishMessage = choice.optString("finishMessage",finishMessage);
        } else {
            JSONObject choice = array(event,"choices").optJSONObject(0);
            if (choice == null) return;
            JSONObject delta = object(choice,"delta");
            if (!delta.isNull("content")) output.append(delta.optString("content"));
            if (!choice.isNull("finish_reason")) reason = choice.getString("finish_reason");
        }
    }

    void checkFinish() throws IOException {
        if (!"STOP".equals(reason) && !"stop".equals(reason)) {
            throw new IOException((reason.isEmpty()?"连接中断，缺少结束标记":"结束原因 "+reason)+" "+finishMessage);
        }
        if (text().trim().isEmpty()) throw new IOException("模型没有返回正文");
    }

    void run(String model, String key, JSONObject body, Stream stream) throws IOException {
        if (!Arrays.asList(MODELS).contains(model)) throw new IOException("未知模型");
        boolean google = "gemini".equals(provider(model));
        String url = google ? "https://generativelanguage.googleapis.com/v1beta/models/"+model+":streamGenerateContent?alt=sse"
                : "https://api.deepseek.com/v1/chat/completions";
        int status = 0;
        try {
            HttpURLConnection http = (HttpURLConnection)new URL(url).openConnection();
            connection = http;
            if (stopped) return;
            http.setConnectTimeout(20000);
            http.setReadTimeout(90000);
            http.setInstanceFollowRedirects(false);
            http.setDoOutput(true);
            http.setRequestMethod("POST");
            http.setRequestProperty("Content-Type","application/json");
            http.setRequestProperty("Accept","text/event-stream");
            http.setRequestProperty(google?"x-goog-api-key":"Authorization",google?key:"Bearer "+key);
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            http.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream sink = http.getOutputStream()) { sink.write(bytes); }
            status = http.getResponseCode();
            responseId = http.getHeaderField("x-request-id");
            InputStream input = status == 200 ? http.getInputStream() : http.getErrorStream();
            if (input == null) throw new IOException("模型服务未返回数据");
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8))) {
                String line;
                StringBuilder frame = new StringBuilder();
                long lastUpdate = 0;
                while (!stopped) {
                    line = reader.readLine();
                    if (status != 200) {
                        if (line == null || frame.length()>2400) throw new IOException(frame.toString());
                        frame.append(line);
                        continue;
                    }
                    if (line != null && !line.isEmpty()) {
                        if (line.startsWith("data:")) frame.append(line.substring(5).trim()).append('\n');
                        continue;
                    }
                    String data = frame.toString().trim();
                    frame.setLength(0);
                    if ("[DONE]".equals(data)) break;
                    if (!data.isEmpty()) {
                        accept(new JSONObject(data),google);
                        long now = System.nanoTime();
                        if (output.length()>0 && now-lastUpdate>60000000L) {
                            stream.update(text());
                            lastUpdate = now;
                        }
                    }
                    if (line == null) break;
                }
            }
            if (!stopped) checkFinish();
        } catch (Exception failure) {
            if (!stopped) throw new IOException((model+"\nHTTP "+status+"\n"+failure.getMessage()+
                    (responseId==null || responseId.isEmpty()?"":"\n请求 ID "+responseId)).replace(key,"[密钥已隐藏]"));
        } finally {
            HttpURLConnection http = connection;
            connection = null;
            if (http != null) http.disconnect();
        }
    }
}
