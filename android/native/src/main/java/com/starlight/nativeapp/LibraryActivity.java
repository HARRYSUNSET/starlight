package com.starlight.nativeapp;

import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static com.starlight.nativeapp.Library.*;

public final class LibraryActivity extends Screen {
    private static final ExecutorService disk = Executors.newSingleThreadExecutor();
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Library db;
    private JSONObject prefs = new JSONObject();
    private JSONObject work;
    private String kind = STORY;
    private String screen = "loading";
    private int version;
    private Generation job;
    private EditText composer;
    private ListView list;
    private Messages adapter;
    private Button send;
    private TextView status;
    private TextView preview;
    private String actorId = "";
    private int firstDirty = Integer.MAX_VALUE;
    private final Runnable saveDraft = this::persist;
    private boolean savingFailed;
    private final Artwork artwork=new Artwork();
    private JSONObject pictureTarget;
    private Runnable pictureRefresh;

    private void picture(LinearLayout body,JSONObject target,boolean avatar,Runnable refresh){
        String key=avatar?"avatar":"backgroundImage";
        String title=avatar?"头像":"对话背景";
        card(body,title,target.optString(key).isEmpty()?"选择图片":"已设置，点击更换或移除",()->
            choose(title,Arrays.asList("选择图片","移除"),i->{
                if(i==1){target.remove(key);persist();refresh.run();return;}
                pictureTarget=target;
                pictureRefresh=refresh;
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("image/*"),avatar?14:13);
            }));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        db = new Library(getApplicationContext());
        loading("打开作品库");
        readSettings();
    }

    private void readSettings() {
        load(db::settings, value -> {
            prefs = value;
            home();
        });
    }

    private <T> void load(Callable<T> read, Action<T> apply) {
        int ticket = ++version;
        disk.execute(() -> {
            try {
                T result = read.call();
                ui.post(() -> {
                    if (ticket!=version || isDestroyed() || isFinishing()) return;
                    try { apply.run(result); }
                    catch (Exception failure) { error(failure.getMessage()); }
                });
            } catch (Exception failure) {
                ui.post(() -> {
                    if (ticket!=version || isDestroyed() || isFinishing()) return;
                    header("操作未完成",null,"返回作品库",this::readSettings);
                    String detail=failure.getClass().getSimpleName()+"\n"+failure.getMessage();
                    LinearLayout body=scroll();
                    card(body,"点此复制错误详情",detail,()->copy(detail));
                    if(work==null)card(body,"返回迁移收件箱","请保留旧版，确认导出已完成后再试。",this::inbox);
                    screen="failed";
                });
            }
        });
    }

    private void loading(String message) {
        screen="loading";
        header(message,null,null,null);
        page.addView(new ProgressBar(this));
    }

    private void write(Runnable save) {
        disk.execute(() -> {
            try { save.run(); }
            catch (Exception failure) {
                ui.post(() -> {
                    savingFailed=true;
                    firstDirty=0;
                    error("本机保存失败，请检查剩余空间。\n"+failure.getMessage());
                });
            }
        });
    }

    private void saveSettings() {
        JSONObject snapshot = Library.copy(prefs);
        write(() -> db.settings(snapshot));
    }

    private void persist() {
        ui.removeCallbacks(saveDraft);
        if (work == null) return;
        if (composer != null) put(work,"draft",composer.getText().toString());
        if("chat".equals(screen) && list!=null && list.getChildCount()>0 && preview==null){
            put(work,"readingPosition",json("index",list.getFirstVisiblePosition(),
                "offset",list.getChildAt(0).getTop()-list.getPaddingTop(),"atLatest",!list.canScrollVertically(1)));
        }
        put(work,"updatedAt",System.currentTimeMillis());
        String category = kind;
        int changed = firstDirty;
        firstDirty = Integer.MAX_VALUE;
        JSONObject snapshot = snapshot(work,category,changed);
        write(() -> {
            try { db.save(snapshot,category,changed); }
            catch (JSONException invalid) { throw new IllegalStateException(invalid); }
        });
    }

    private void dirty(int index) { firstDirty = Math.min(firstDirty,index); }
    private boolean room() { return ROOM.equals(kind); }
    private JSONArray history() { return array(work,messages(kind)); }
    private String modelKey() { return room()?"roomModel":"storyModel"; }
    private String model() { return prefs.optString(modelKey(),Generation.MODELS[0]); }
    private String memoryKey() { return room()?"roomMemorySettings":"storyMemorySettings"; }
    private int limit() { return object(prefs,memoryKey()).optInt("maxOutputTokens",16000); }
    private String key() { return getSharedPreferences("provider",MODE_PRIVATE).getString(Generation.provider(model()),""); }

    @Override protected void onPause() {
        if (work!=null) persist();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (job!=null) job.cancel();
        network.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        disk.execute(db::close);
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (job!=null) { stop(); return; }
        if ("editor".equals(screen)) {returnTo(editorBack); return;}
        if ("loading".equals(screen)) return;
        if ("chat".equals(screen)) home();
        else if (work!=null) chat();
        else if ("home".equals(screen) || "failed".equals(screen)) super.onBackPressed();
        else home();
    }

    private void tabs(String active) {
        LinearLayout bar=tabBar(active.equals(STORY)?0:active.equals(ROOM)?1:2);
        bar.setBackgroundColor(surface);
        pad(bar,8,6);
        for (String tab : new String[]{STORY,ROOM,"settings"}) {
            Button b=button(tab.equals(STORY)?"剧情":tab.equals(ROOM)?"房间":"我的",()->{
                if ("settings".equals(tab)) settings();
                else { kind=tab; home(); }
            });
            tabButton(b,tab.equals(STORY)?"book":tab.equals(ROOM)?"chat":"person",active.equals(tab));
            bar.addView(b,stretch());
        }
        dock(bar);
    }

    private void home() {
        if (job!=null) return;
        if (work!=null) {
            if (savingFailed) {
                savingFailed=false;
                persist();
                toast("已重新尝试保存，请确认后返回");
                return;
            }
            persist();
        }
        hideKeyboard();
        work=null;
        composer=null;
        actorId="";
        screen="home";
        header("星陽之语",null,"＋ 新建",this::createWork);
        LinearLayout brand=(LinearLayout)page.getChildAt(0);
        ImageView mark=new ImageView(this);
        mark.setImageResource(R.drawable.starlight);
        brand.addView(mark,0,new LinearLayout.LayoutParams(dp(42),dp(42)));
        pad(brand,16,10);
        brand.setBackgroundColor(surface);
        LinearLayout content=scroll();
        TextView heading=label(room()?"房间":"剧情",23,ink);heading.setTypeface(Typeface.DEFAULT_BOLD);
        pad(heading,2,4);content.addView(heading);
        TextView description=label(room()?"双人或多人互动，角色知识与记忆彼此隔离。":"把漫长的故事，慢慢写下去。",14,muted);
        description.setPadding(dp(2),0,0,dp(16));content.addView(description);
        tabs(kind);
        load(()->db.list(kind),works->{
            if (works.isEmpty()) {
                card(content,room()?"创建一个房间":"写下第一个故事","也可以从「我的」导入旧版备份。",this::createWork);
                return;
            }
            for (JSONObject item:works) {
                String id=item.getString("id");
                String subtitle=item.optString("subtitle");
                card(content,item.optString("name"),(subtitle.isEmpty()?"":subtitle+"\n")+item.optInt("count")+" 条消息",()->{
                    String selected=kind;
                    loading("正在打开作品");
                    load(()->db.load(id,selected),value->{work=value; chat();});
                });
                content.getChildAt(content.getChildCount()-1).setOnLongClickListener(v->{
                    confirm("删除作品","删除「"+item.optString("name")+"」及全部本地消息？",()->{
                        write(()->db.delete(id));
                        home();
                    });
                    return true;
                });
            }
        });
    }

    private void createWork() {
        prompt(room()?"新房间名称":"新剧情名称","",false,name->{
            if (name.trim().isEmpty()) throw new IllegalArgumentException("请输入名称");
            version++;
            work=json("id",id(),"name",name.trim(),messages(kind),new JSONArray(),"createdAt",System.currentTimeMillis());
            if (room()) {put(work,"roomType","group");put(work,"basePrompt",Prompts.ROOM_RULES);}
            else put(work,"storyRules",Prompts.RULES);
            put(work,"stylePrompt",room()?Prompts.ROOM_STYLE:Prompts.STORY_STYLE);
            dirty(0);
            persist();
            editWork();
        });
    }

    private void settings() {
        version++;
        screen="settings";
        header("我的",null,null,null);
        LinearLayout content=scroll();
        sectionTitle(content,"数据安全");
        card(content,"从手机旧版迁移","在 3.7.3 导出全部数据，保存位置选「星陽迁移」。点这里接收和核对。",this::inbox);
        card(content,"备份与恢复","导入已有 JSON 文件或导出完整备份",this::files);
        sectionTitle(content,"模型与接口");
        card(content,"剧情模型",prefs.optString("storyModel",Generation.MODELS[0]),()->selectModel("storyModel",this::settings));
        card(content,"房间模型",prefs.optString("roomModel",Generation.MODELS[0]),()->selectModel("roomModel",this::settings));
        for (String provider:new String[]{"deepseek","gemini"}) {
            String name=provider.equals("gemini")?"Gemini":"DeepSeek";
            card(content,name+" API Key",getSharedPreferences("provider",MODE_PRIVATE).getString(provider,"").isEmpty()
                    ?"未填写":"已保存在本机",()->editKey(provider,name));
        }
        sectionTitle(content,"写作与提示词");
        if(!prefs.has("storyGlobalPrompt"))put(prefs,"storyGlobalPrompt",Prompts.GLOBAL);
        if(!prefs.has("storyNaturalStylePrompt"))put(prefs,"storyNaturalStylePrompt",Prompts.STYLE);
        properties(content,prefs,this::settings,"storyGlobalPrompt","全局剧情提示","storyNaturalStylePrompt","自然文风提示词");
        toggle(content,"剧情自然文风增强",group(prefs,"storyMemorySettings"),"naturalStyle",true,this::settings);
        card(content,"文风工坊",array(prefs,"styleProfiles").length()+" 份档案",this::styles);
        sectionTitle(content,"外观");
        card(content,"气泡字号",bubbleSize()+" sp  ·  仅调整剧情和房间的消息正文",this::bubbleSettings);
        card(content,"深色模式",dark?"已开启":"已关闭",()->{
            getSharedPreferences("display",MODE_PRIVATE).edit().putBoolean("dark",!dark).apply();
            recreate();
        });
        sectionTitle(content,"星陽之语  4.0.0");
        tabs("settings");
    }

    private static final int MIN_BUBBLE=12, MAX_BUBBLE=22, DEFAULT_BUBBLE=15;

    private int bubbleSize(){
        int size=getSharedPreferences("display",MODE_PRIVATE).getInt("bubbleSp",DEFAULT_BUBBLE);
        return Math.max(MIN_BUBBLE,Math.min(size,MAX_BUBBLE));
    }

    private TextView messageText(String text){
        TextView view=label(text,bubbleSize(),ink);
        pad(view,15,12);
        view.setLineSpacing(dp(6),1);
        return view;
    }

    private void bubbleSettings(){
        LinearLayout body=column();
        pad(body,12,6);
        LinearLayout sample=column();
        sample.setBackground(rounded(background,18));
        pad(sample,12,12);
        TextView outgoing=messageText("今晚能看到星星吗？");
        outgoing.setBackground(bubble(true));
        LinearLayout.LayoutParams align=new LinearLayout.LayoutParams(-2,-2);
        align.gravity=Gravity.END;align.bottomMargin=dp(10);
        sample.addView(outgoing,align);
        TextView incoming=messageText("云层渐渐散开，远处的灯塔亮了起来。");
        incoming.setBackground(bubble(false));
        sample.addView(incoming,new LinearLayout.LayoutParams(-2,-2));
        body.addView(sample);
        TextView value=label("",14,accent);
        value.setGravity(Gravity.CENTER);
        pad(value,0,10);
        body.addView(value);
        SeekBar slider=new SeekBar(this);
        slider.setMax(MAX_BUBBLE-MIN_BUBBLE);
        slider.setMinHeight(dp(48));
        slider.setContentDescription("气泡字号");
        slider.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
        slider.setThumbTintList(android.content.res.ColorStateList.valueOf(accent));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar bar,int progress,boolean user){
                int size=progress+MIN_BUBBLE;
                incoming.setTextSize(size);
                outgoing.setTextSize(size);
                value.setText(size+" sp"+(size==17?"  ·  旧版字号":size==DEFAULT_BUBBLE?"  ·  默认":""));
                bar.setContentDescription("气泡字号 "+size+" sp");
            }
            public void onStartTrackingTouch(SeekBar bar){}
            public void onStopTrackingTouch(SeekBar bar){}
        });
        slider.setProgress(bubbleSize()-MIN_BUBBLE);
        if(value.length()==0)value.setText(bubbleSize()+" sp");
        body.addView(slider);
        body.addView(label("仅调整剧情和房间的气泡正文，包括流式生成中的文字。",14,muted));
        new Sheet(this).setTitle("气泡字号").setView(body)
            .setNegativeButton("取消",null).setPositiveButton("保存",(dialog,id)->{
                getSharedPreferences("display",MODE_PRIVATE).edit()
                    .putInt("bubbleSp",slider.getProgress()+MIN_BUBBLE).apply();
                settings();
            }).show();
    }

    private void sectionTitle(LinearLayout parent,String name){
        TextView title=label(name,14,accent);
        title.setTypeface(Typeface.DEFAULT_BOLD);pad(title,4,10);parent.addView(title);
    }

    private void files(){
        LinearLayout content=editor("备份与恢复",this::settings);
        card(content,"从手机旧版迁移","打开星陽迁移收件箱",this::inbox);
        card(content,"导入备份副本","支持 3.7.3 JSON 备份，已有作品会保留。",()->{
            Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(intent,10);
        });
        card(content,"导出完整备份","保存剧情、房间、设定和文风，密钥除外。",()->{
            Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE,"Starlight-"+System.currentTimeMillis()+".json");
            startActivityForResult(intent,11);
        });
    }

    private void editKey(String provider,String name) {
        EditText editor=new EditText(this);
        editor.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        editor.setHint("输入新密钥");
        editor.setSaveEnabled(false);
        new Sheet(this).setTitle(name+" API Key").setView(editor).setNegativeButton("取消",null)
                .setNeutralButton("移除",(d,i)->{
                    getSharedPreferences("provider",MODE_PRIVATE).edit().remove(provider).apply();
                    settings();
                }).setPositiveButton("保存",(d,i)->{
                    String text=editor.getText().toString().trim();
                    if (!text.isEmpty()) getSharedPreferences("provider",MODE_PRIVATE).edit().putString(provider,text).apply();
                    settings();
                }).show();
    }

    private void selectModel(String field,Runnable done) {
        choose("选择模型",Arrays.asList(Generation.MODELS),i->{
            put(prefs,field,Generation.MODELS[i]);
            saveSettings();
            done.run();
        });
    }

    @Override protected void onActivityResult(int code,int result,Intent intent) {
        super.onActivityResult(code,result,intent);
        if (result!=RESULT_OK || intent==null || intent.getData()==null) return;
        Uri uri=intent.getData();
        if(code==15){
            loading("读取写作档案");
            load(()->{
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                try(InputStream in=getContentResolver().openInputStream(uri)){
                    if(in==null)throw new IOException("无法读取文件");
                    int n;byte[] block=new byte[8192];
                    while((n=in.read(block))!=-1){
                        if(bytes.size()+n>2097152)throw new IOException("写作档案不能超过 2 MB");
                        bytes.write(block,0,n);
                    }
                }
                String text=bytes.toString("UTF-8").replaceFirst("^\uFEFF","").trim();
                if(text.startsWith("{")){
                    JSONObject data=new JSONObject(text);
                    if(!"starlight-writing-skill".equals(data.optString("format"))||data.optInt("version")!=1)
                        throw new IOException("此处只接收文风档案，作品请从备份与恢复导入。");
                    JSONObject item=data.getJSONObject("profile");stripSecrets(item);
                    if(item.optJSONObject("skill")==null&&object(item,"analysis").optJSONArray("factors")==null)
                        throw new IOException("档案缺少写作规则和因子");
                    return put(item,"id",id());
                }
                if(text.isEmpty()||text.indexOf(0)>=0||text.startsWith("["))throw new IOException("请选择文风 JSON 或文本说明");
                String content=text.replaceFirst("(?s)^---\\s*\\n.*?\\n---\\s*","");
                return json("id",id(),"name",Craft.shortText(content.split("\n")[0].replaceFirst("^#+\\s*",""),60),
                    "skill",json("manual",Craft.shortText(content,12000)),"strength",70);
            },p->{
                styles();
                confirm("导入文风副本",p.optString("name","写作档案")+"。应用前请核对档案中的写作要求。",()->{
                    put(prefs,"styleProfiles",array(prefs,"styleProfiles").put(p));saveSettings();styles();
                });
            });
        }else if(code==16&&exportProfile!=null){
            JSONObject p=exportProfile;exportProfile=null;
            loading("导出文风档案");
            load(()->{
                stripSecrets(p);
                byte[] bytes=json("format","starlight-writing-skill","version",1,"profile",p).toString().getBytes(StandardCharsets.UTF_8);
                if(bytes.length>2097152)throw new IOException("文风档案超过 2 MB，请使用完整备份。");
                try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                    if(out==null)throw new IOException("无法写入文件");
                    out.write(bytes);
                }
                return true;
            },ok->{styles();toast("文风档案已导出");});
        }else if((code==13||code==14)&&pictureTarget!=null && work!=null){
            JSONObject target=pictureTarget;
            Runnable refresh=pictureRefresh;
            pictureTarget=null;pictureRefresh=null;
            loading("读取图片");
            load(()->Artwork.read(getContentResolver(),uri,code==14?384:1440),data->{
                put(target,code==14?"avatar":"backgroundImage",data);
                persist();refresh.run();
            });
        }else if(code==12 && work!=null){
            String savedKind=kind,workId=work.optString("id");
            persist();
            loading("正在导出正文");
            load(()->{
                JSONObject saved=db.load(workId,savedKind);
                JSONArray lines=array(saved,messages(savedKind));
                try(OutputStream stream=getContentResolver().openOutputStream(uri,"wt")){
                    if(stream==null)throw new IOException("无法写入文件");
                    Writer writer=new BufferedWriter(new OutputStreamWriter(stream,StandardCharsets.UTF_8));
                    writer.write(saved.optString("name")+"\n\n");
                    for(int i=0;i<lines.length();i++){
                        JSONObject line=lines.getJSONObject(i);
                        if(ROOM.equals(savedKind))writer.write(speaker(line)+"\n");
                        else if(!"assistant".equals(line.optString("role")))continue;
                        writer.write(line.optString("content")+"\n\n");
                    }
                    writer.flush();
                }
                return true;
            },ok->{toast("正文已导出");chat();});
        }else if (code==10) {
            loading("正在核对备份");
            load(()->{
                File temp=File.createTempFile("transfer-",".json",getCacheDir());
                try{
                    try(InputStream input=getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(temp)){
                        if(input==null)throw new IOException("无法打开此文件，请在系统文件选择器中重新选择");
                        byte[] buffer=new byte[65536];int n;long total=0;
                        while((n=input.read(buffer))!=-1){
                            total+=n;
                            if(total>256L*1024*1024)throw new IOException("文件超过 256 MB，请按作品导出");
                            out.write(buffer,0,n);
                        }
                    }
                    return new Checked(temp,true,new Transfer(db).inspect(temp));
                }catch(Exception e){temp.delete();throw e;}
            },this::review);
        } else if (code==11) {
            loading("正在导出并回读校验");
            load(()->{
                java.security.MessageDigest expected=java.security.MessageDigest.getInstance("SHA-256");
                try (OutputStream out=getContentResolver().openOutputStream(uri,"wt")) {
                    if(out==null) throw new IOException("无法写入文件");
                    db.export(new java.security.DigestOutputStream(out,expected));
                }
                java.security.MessageDigest actual=java.security.MessageDigest.getInstance("SHA-256");
                long bytes=0;
                try(InputStream in=getContentResolver().openInputStream(uri)){
                    if(in==null)throw new IOException("无法读取");
                    byte[] buffer=new byte[65536];int n;
                    while((n=in.read(buffer))!=-1){actual.update(buffer,0,n);bytes+=n;}
                }catch(IOException e){throw new IOException("文件已写入，但无法重新打开核对。建议选择本机下载目录重试。");}
                if(!java.security.MessageDigest.isEqual(expected.digest(),actual.digest()))throw new IOException("文件保存不完整，校验失败。请换本机下载目录重试。");
                String name="Starlight 备份";
                try(android.database.Cursor c=getContentResolver().query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){
                    if(c!=null&&c.moveToFirst())name=c.getString(0);
                }catch(Exception ignored){}
                return name+"\n"+android.text.format.Formatter.formatFileSize(this,bytes);
            },description->{
                files();
                new Sheet(this).setTitle("保存成功，文件校验一致").setMessage(description+"\n\n文件位于刚才选定的位置。")
                    .setPositiveButton("完成",null).setNeutralButton("分享备份",(dialog,which)->{
                        Intent share=new Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM,uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(share,"备份包含个人作品，请谨慎选择接收方"));
                    }).show();
            });
        }
    }

    private static final class Checked{
        final File file;final boolean temp;final Transfer.Report report;
        Checked(File f,boolean t,Transfer.Report r){file=f;temp=t;report=r;}
        void cleanup(){if(temp)file.delete();}
    }
    private void inbox(){
        LinearLayout body=editor("迁移收件箱",this::settings);
        card(body,"手机内直接迁移","旧版「我的 → 备份与恢复 → 导出全部数据」。在保存页面点左上角菜单，选「星陽迁移」再保存。等旧版提示成功后回来刷新。",null);
        card(body,"找不到星陽迁移？","选下载目录保存，点此进入备份与恢复，选择导入备份副本。",this::files);
        card(body,"刷新收件箱","只读取旧版交给这里的备份。长按可删除中转文件。",this::inbox);
        File[] files=MigrationProvider.directory(this).listFiles(f->MigrationProvider.valid(f.getName()));
        if(files==null||files.length==0){card(body,"尚未收到备份","请保留旧版及其数据。",null);return;}
        Arrays.sort(files,(a,b)->Long.compare(b.lastModified(),a.lastModified()));
        for(File f:files){
            String date=java.text.DateFormat.getDateTimeInstance().format(new Date(f.lastModified()));
            card(body,date,android.text.format.Formatter.formatFileSize(this,f.length())+"  ·  点此核对",()->{
                loading("正在核对备份");
                load(()->new Checked(f,false,new Transfer(db).inspect(f)),this::review);
            });
            body.getChildAt(body.getChildCount()-1).setOnLongClickListener(v->{
                confirm("删除中转文件","只删除本次备份文件，已导入的作品和旧版数据都保留。",()->{
                    if(!f.delete())toast("无法删除");inbox();
                });return true;
            });
        }
    }
    private void review(Checked checked){
        Transfer.Report r=checked.report;
        boolean full="all".equals(r.scope);
        boolean repeated=getSharedPreferences("imports",MODE_PRIVATE).contains(r.digest);
        Runnable back=()->{checked.cleanup();if(checked.temp)settings();else inbox();};
        LinearLayout body=editor("核对迁移内容",back);
        card(body,full?"完整备份":"单个作品",r.info(),null);
        if(repeated)card(body,"这份备份已经导入过","继续会新增重复的作品副本。",null);
        card(body,"导入方式","已有作品保留。密钥需要单独填写。迁移过程在本机完成，不会调用模型。",null);
        if(full)card(body,"迁移全部作品和全局设置","用旧版的全局提示词、自然文风、模型与记忆设置替换新版对应设置。",()->confirm("确认迁移","将更新原生版全局设置，并追加备份中的作品。",()->commit(checked,true)));
        card(body,"仅追加作品与文风","保留新版现有的全局设置。",()->commit(checked,false));
    }
    private void commit(Checked checked,boolean restore){
        loading("正在写入作品库，请保持应用打开");
        load(()->{
            try{return new Transfer(db).commit(checked.file,checked.report,restore);}
            finally{checked.cleanup();}
        },result->{
            getSharedPreferences("imports",MODE_PRIVATE).edit().putBoolean(result.digest,true).apply();
            load(db::settings,saved->{
                prefs=saved;kind=result.stories>0?STORY:ROOM;home();
                new Sheet(this).setTitle("迁移完成").setMessage(result.info()+"\n\n"+(restore?"已同步备份中的全局设置。":"已保留当前全局设置。")+"请核对作品，暂时保留旧版。").setPositiveButton("知道了",null).show();
            });
        });
    }

    private JSONArray members() { return array(work,"participants"); }
    private JSONObject actor(String id) {
        for (int i=0;i<members().length();i++) {
            JSONObject member=members().optJSONObject(i);
            if (member!=null && id.equals(member.optString("id"))) return member;
        }
        return new JSONObject();
    }

    private String speaker(JSONObject message) {
        if ("user".equals(message.optString("role"))) return "你";
        if ("system".equals(message.optString("role"))) return "场景";
        if (!room()) return work.optString("name");
        return actor(message.optString("speakerId")).optString("name","房间角色");
    }

    private void chat() {
        screen="chat";
        if (room() && (!actor(actorId).has("id") || !Generation.present(work,actor(actorId)))) {
            actorId="";
            for (int i=0;i<members().length();i++) {
                JSONObject m=members().optJSONObject(i);
                if (Generation.present(work,m)) {actorId=m.optString("id");break;}
            }
        }
        header(work.optString("name"),this::home,"作品设置",()->{if (job==null) editWork();});
        LinearLayout actions=row();
        actions.setBackgroundColor(surface);
        actions.addView(button("定位",this::locate),stretch());
        Button speakerButton=button(room()?actor(actorId).optString("name","添加成员"):"章节",()->{
            if (job==null) {if(room()) pickActor();else chapters();}
        });
        speakerButton.setSingleLine();speakerButton.setEllipsize(android.text.TextUtils.TruncateAt.END);
        actions.addView(speakerButton,stretch());
        actions.addView(button("工具",()->{if(job==null) tools();}),stretch());
        actions.addView(button("最新",()->list.setSelection(adapter.getCount()-1)),stretch());
        actions.setPadding(dp(6),0,dp(6),dp(9));
        for(int i=0;i<actions.getChildCount();i++){
            Button b=(Button)actions.getChildAt(i);
            toolButton(b,b==speakerButton&&room()?null:b.getText().toString());
            ((LinearLayout.LayoutParams)b.getLayoutParams()).setMargins(dp(3),0,dp(3),0);
        }
        page.addView(actions);
        list=new ListView(this);
        list.setBackgroundColor(background);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0x309630ff));
        String backgroundData=work.optString("backgroundImage");
        if(!backgroundData.isEmpty()){
            ListView target=list;
            disk.execute(()->{
                android.graphics.Bitmap bitmap=artwork.picture(backgroundData,1440);
                ui.post(()->{
                    if(target!=list || bitmap==null || isDestroyed())return;
                    android.graphics.drawable.BitmapDrawable drawable=new android.graphics.drawable.BitmapDrawable(getResources(),bitmap);
                    drawable.setAlpha(105);target.setBackground(drawable);
                });
            });
        }
        list.setDivider(null);
        list.setStackFromBottom(true);
        list.setClipToPadding(false);
        pad(list,12,8);
        adapter=new Messages();
        list.setAdapter(adapter);
        list.setOnItemLongClickListener((parent,view,index,id)->{
            if (index<history().length() && job==null) messageActions(index);
            return true;
        });
        page.addView(list,fill());
        status=label(model(),12,muted);
        status.setBackground(touch(rounded(surface,0)));pad(status,16,6);
        status.setCompoundDrawables(null,null,icon("down",accent,16),null);
        status.setOnClickListener(v->{if(job==null)selectModel(modelKey(),()->status.setText(model()));});
        page.addView(status);
        LinearLayout bottom=row();
        pad(bottom,10,8);
        composer=new EditText(this);
        composer.setTextColor(ink);
        composer.setHintTextColor(muted);
        composer.setHint(room()?"说点什么…":"写下本章要求…");
        composer.setMaxLines(5);
        styleField(composer);
        composer.setText(work.optString("draft"));
        pad(composer,12,12);
        composer.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable value){
                ui.removeCallbacks(saveDraft);
                ui.postDelayed(saveDraft,450);
            }
        });
        bottom.addView(composer,stretch());
        send=button("发送",()->{if(job!=null)stop();else sendMessage(false);});
        sending(false);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-2,-2);
        params.leftMargin=dp(8);
        bottom.addView(send,params);
        dock(bottom);
        JSONObject reading=object(work,"readingPosition");
        int position=reading.optInt("index",-1);
        if(position>=0 && position<history().length() && !reading.optBoolean("atLatest"))
            list.setSelectionFromTop(position,reading.optInt("offset"));
        else list.setSelection(Math.max(0,history().length()-1));
    }

    private void sending(boolean busy){
        send.setText(busy?"停止":"发送");
        if(busy)send.setBackground(touch(rounded(0xffc13247,16)));
        else primary(send);
        if(send.isAttachedToWindow()){
            send.setAlpha(.5f);
            send.animate().alpha(1).setDuration(180).start();
        }
    }

    private final class Messages extends BaseAdapter {
        public int getCount(){return history().length()+(preview==null?0:1);}
        public JSONObject getItem(int i){return history().optJSONObject(i);}
        public long getItemId(int i){return i;}
        public int getViewTypeCount(){return 2;}
        public int getItemViewType(int i){return getItem(i)==null?1:0;}
        public View getView(int index,View recycled,ViewGroup parent){
            JSONObject message=getItem(index);
            if (message==null) return preview;
            LinearLayout block=(LinearLayout)recycled;
            if (block==null) {
                block=column();
                pad(block,0,6);
                TextView title=label("",13,muted);
                pad(title,6,4);
                block.addView(title);
                TextView body=messageText("");
                block.addView(body);
            }
            boolean user="user".equals(message.optString("role"));
            TextView title=(TextView)block.getChildAt(0);
            title.setGravity(user?Gravity.END:Gravity.START);
            String avatar=room()&&!user?actor(message.optString("speakerId")).optString("avatar"):"";
            boolean changed=title.getTag()!=avatar;
            if(changed){
                title.setTag(avatar);
                title.setCompoundDrawables(null,null,null,null);
            }
            if(changed && !avatar.isEmpty()){
                disk.execute(()->{
                    android.graphics.Bitmap bitmap=artwork.picture(avatar,128);
                    ui.post(()->{
                        if(bitmap==null || title.getTag()!=avatar || isDestroyed())return;
                        android.graphics.drawable.BitmapDrawable icon=new android.graphics.drawable.BitmapDrawable(getResources(),bitmap);
                        icon.setBounds(0,0,dp(28),dp(28));
                        title.setCompoundDrawablePadding(dp(6));
                        title.setCompoundDrawables(icon,null,null,null);
                    });
                });
            }
            title.setText(speaker(message)+"  ·  #"+(index+1)+(message.optBoolean("bookmarked")?"  ★":""));
            TextView body=(TextView)block.getChildAt(1);
            body.setText(message.optString("content"));
            body.setTextColor(ink);
            body.setBackground(bubble(user));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(user?-2:-1,-2);
            lp.gravity=user?Gravity.END:Gravity.START;
            if(user)lp.leftMargin=dp(32);
            body.setLayoutParams(lp);
            return block;
        }
    }

    private void pickActor() {
        List<String> names=new ArrayList<>(),ids=new ArrayList<>();
        for (int i=0;i<members().length();i++) {
            JSONObject m=members().optJSONObject(i);
            if (!Generation.present(work,m)) continue;
            names.add(m.optString("name"));
            ids.add(m.optString("id"));
        }
        if (names.isEmpty()) {if(members().length()>0)sceneEditor();else characters();return;}
        choose("选择发言角色",names,i->{actorId=ids.get(i);persist();chat();});
    }

    private void messageActions(int index) {
        JSONObject msg=history().optJSONObject(index);
        List<String> actions=new ArrayList<>(Arrays.asList("复制",msg.optBoolean("bookmarked")?"取消收藏":"收藏","编辑"));
        if (index==history().length()-1) {
            actions.add("撤回");
            if ("assistant".equals(msg.optString("role"))) actions.add("重新生成");
        }
        int revisions=actions.size();
        JSONArray versions=array(msg,"previousVersions");
        if(versions.length()>0)actions.add("历史版本");
        int exampleIndex=actions.size();
        if(!room()&&"user".equals(msg.optString("role")))actions.add("灵感样本设置");
        choose("消息 #"+(index+1),actions,i->{
            if(i==exampleIndex){
                choose("用这条输入学习构思形式",Arrays.asList("优先参考","自动选择","不作为样本"),n->{
                    put(msg,"inspirationExample",n==0);put(msg,"inspirationExcluded",n==2);
                    dirty(index);persist();toast("已更新灵感样本");
                });return;
            }
            if(i==revisions){
                List<String> labels=new ArrayList<>();
                for(int n=0;n<versions.length();n++){
                    String old=versions.getJSONObject(n).optString("content");
                    labels.add(old.substring(0,Math.min(70,old.length())));
                }
                choose("历史版本",labels,n->prompt("确认恢复",versions.getJSONObject(n).optString("content"),true,value->{
                    revise(msg,value);dirty(index);persist();adapter.notifyDataSetChanged();
                }));
                return;
            }
            if (i==0) copy(msg.optString("content"));
            if (i==1) {
                put(msg,"bookmarked",!msg.optBoolean("bookmarked"));
                dirty(index);persist();adapter.notifyDataSetChanged();
            }
            if (i==2) prompt("编辑正文",msg.optString("content"),true,value->{
                if (value.trim().isEmpty()) throw new IllegalArgumentException("正文不能为空");
                revise(msg,value);
                dirty(index);persist();adapter.notifyDataSetChanged();
            });
            if (i==3) confirm("撤回消息","将移除最后一条消息，已整理的记忆和进展需自行核对。",()->{
                Maintenance.invalidate(work,room(),index,msg);
                history().remove(index);
                if(room())RoomState.undo(work,msg);
                JSONArray marks=array(work,"chapters");
                for(int n=marks.length()-1;n>=0;n--)if(marks.optJSONObject(n).optInt("index")>=index)marks.remove(n);
                persist();adapter.notifyDataSetChanged();
            });
            if (i==4) sendMessage(true);
        });
    }

    private void revise(JSONObject msg,String value) {
        for(int i=history().length()-1;i>=0;i--)if(history().optJSONObject(i)==msg){
            Maintenance.invalidate(work,room(),i,msg);break;
        }
        JSONArray previous=array(msg,"previousVersions");
        while(previous.length()>=5)previous.remove(0);
        previous.put(json("content",msg.optString("content"),"createdAt",System.currentTimeMillis()));
        put(msg,"previousVersions",previous);
        put(msg,"content",value);
    }

    private void stop() {
        if(job!=null) { job.cancel(); if(status!=null)status.setText("正在停止…"); }
    }

    private JSONObject message(String role,String text) {
        JSONObject m=json("id",id(),"role",role,"content",text,"createdAt",System.currentTimeMillis());
        if(!room()&&role.equals("user")){
            if(text.equals(work.optString("suggestedDraft").trim()))put(m,"inspirationGenerated",true);
            work.remove("suggestedDraft");
        }
        if(room()) {
            put(m,"kind",role.equals("system")?"narration":"message");
            if(role.equals("assistant")) put(m,"speakerId",actorId);
            JSONObject last=history().optJSONObject(history().length()-1);
            put(m,"turnId",role.equals("assistant") && last!=null?last.optString("turnId",id()):id());
        }
        return m;
    }

    private void append(JSONObject m) {
        dirty(history().length());
        if(room())RoomState.update(work,m,null);
        history().put(m);
        persist();
        adapter.notifyDataSetChanged();
        list.setSelection(history().length()-1);
    }

    private void sendMessage(boolean regenerate) {
        if(job!=null)return;
        if(key().isEmpty()){error("请先到「我的」填写 "+Generation.provider(model())+" 密钥");return;}
        String text=composer.getText().toString().trim();
        int end=history().length();
        if(regenerate && room()){
            String original=history().optJSONObject(end-1).optString("speakerId");
            if(!actor(original).has("id")||!Generation.present(work,actor(original))){
                error("原发言角色已离场或停用，请先在作品设置中恢复。");return;
            }
            if(!original.equals(actorId)){persist();actorId=original;chat();}
        }
        if(room() && !actor(actorId).has("name")) {pickActor();return;}
        if(!regenerate && !text.isEmpty()){
            composer.setText("");
            append(message("user",text));
            end++;
        }
        final int index=regenerate?end-1:end;
        generate(index,"",reply->{
            if(regenerate){
                revise(history().optJSONObject(index),reply);
                dirty(index);persist();adapter.notifyDataSetChanged();
            } else append(message("assistant",reply));
            maintain(()->{});
        });
    }

    private void maintain(Runnable done){
        Maintenance plan=new Maintenance(work,object(prefs,memoryKey()),room(),actor(actorId));
        if(!plan.judge&&!plan.summarize){done.run();return;}
        if(plan.judge && plan.summarize){
            plan.summarize=false;
            record(plan,()->{
                plan.summarize=true;plan.judge=false;
                record(plan,done);
            });
        }else record(plan,done);
    }
    private void record(Maintenance plan,Runnable done){
        String selected=model(),token=key();
        JSONObject request;
        try{
            JSONArray input=new JSONArray().put(json("role","user","content",plan.task(work,actor(actorId))));
            request=Generation.request(selected,"只根据所给材料完成记录。请只返回 JSON。",input,4096,false);
        }catch(Exception e){error(e.getMessage());return;}
        Generation running=new Generation();
        job=running;sending(true);
        status.setText(plan.judge?"正文已保存 · 正在判定关系":"正文已保存 · 正在整理记忆");
        network.execute(()->{
            String failure=null;
            try{running.run(selected,token,request,unused->{});}catch(Exception e){failure=e.toString();}
            String issue=failure;
            ui.post(()->{
                if(isDestroyed()||job!=running)return;
                job=null;sending(false);status.setText(selected);
                if(running.cancelled()){toast("已停止自动处理，保留正文");return;}
                try{
                    if(issue!=null)throw new IOException(issue);
                    plan.apply(work,running.text());persist();
                    status.setText(selected+(plan.judge?" · 已检查关系":" · 已更新摘要"));
                }catch(Exception e){error("正文已保留，自动处理未完成。\n"+e.getMessage());return;}
                done.run();
            });
        });
    }

    private void generate(int end,String task,Action<String> success) {
        if(job!=null)return;
        String selected=model(),token=key();
        if(token.isEmpty()){error("请先到「我的」填写 "+Generation.provider(selected)+" 密钥");return;}
        if(room() && !actor(actorId).has("name")){pickActor();return;}
        JSONArray turns=new JSONArray();
        JSONObject config=object(prefs,memoryKey());
        int start=Recall.liveStart(history(),end,config,object(work,room()?"sharedMemory":"memory"),room());
        for(int i=start;i<end;i++){
            JSONObject m=history().optJSONObject(i);
            if(room() && ("control".equals(m.optString("kind")) || "intimacy-node".equals(m.optString("kind"))))continue;
            String body=m.optString("content");
            if(body.trim().isEmpty())continue;
            boolean self="assistant".equals(m.optString("role")) && (!room()||actorId.equals(m.optString("speakerId")));
            if(room() && !self)body=speaker(m)+"："+body;
            turns.put(json("role",self?"assistant":"user","content",body));
        }
        if(!task.isEmpty() || turns.length()==0 || "assistant".equals(turns.optJSONObject(turns.length()-1).optString("role")))
            turns.put(json("role","user","content",task.isEmpty()?(room()?"请接着回应。":"请继续写下一段正文。"):task));
        JSONObject context=work;
        if(task.isEmpty()&&end<history().length()){
            context=snapshot(work,kind,Integer.MAX_VALUE);
            Maintenance.invalidate(context,room(),end,history().optJSONObject(end));
        }
        String system=Generation.instructions(context,prefs,room(),actor(actorId),Generation.query(history(),end,""),end);
        if(end==0 && task.startsWith("仅分析下列样文"))system="请只分析用户提供的样文。";
        if(!task.isEmpty()&&!task.startsWith("撰写第 "))system+="\n本次为独立编辑任务，以最后一条任务要求为准，无需扮演角色或续写。";
        final JSONObject request;
        try {request=Generation.request(selected,system,turns,limit(),"enabled".equals(object(prefs,memoryKey()).optString("thinkingMode")));}
        catch(Exception e){error(e.getMessage());return;}
        hideKeyboard();
        Generation running=new Generation();
        job=running;
        sending(true);
        status.setText(selected+"  ·  等待回复");
        preview=messageText("正在生成…");
        preview.setBackground(bubble(false));
        preview.setTranslationY(dp(14));
        preview.setScaleY(.86f);
        preview.animate().translationY(0).scaleY(1).setDuration(360).setInterpolator(Motion::spring).start();
        adapter.notifyDataSetChanged();
        list.setSelection(adapter.getCount()-1);
        network.execute(()->{
            String failure=null;
            try{
                running.run(selected,token,request,partial->ui.post(()->{
                    if(job!=running || running.cancelled() || isDestroyed())return;
                    boolean follow=list.getLastVisiblePosition()==adapter.getCount()-1 && !list.canScrollVertically(1);
                    preview.setText(partial);
                    status.setText(selected+"  ·  "+partial.length()+" 字");
                    if(follow)list.setSelection(adapter.getCount()-1);
                }));
            }catch(Exception e){failure=e.toString();}
            final String problem=failure;
            ui.post(()->{
                if(isDestroyed() || job!=running)return;
                job=null;
                sending(false);status.setText(selected);
                preview=null;adapter.notifyDataSetChanged();
                String result=running.text();
                if(problem!=null || running.cancelled()){
                    if(!result.isEmpty()){
                        JSONArray drafts=array(work,"nativeDrafts");
                        drafts.put(json("content",result,"createdAt",System.currentTimeMillis()));
                        put(work,"nativeDrafts",drafts);persist();
                    }
                    String note=result.isEmpty()?"":"\n已保存在「工具 → 中断草稿」。";
                    if(running.cancelled())toast("已停止"+note);
                    else error(problem+note);
                    return;
                }
                try {success.run(result);}catch(Exception e){error(e.getMessage());}
            });
        });
    }

    private void locate() {
        choose("定位",Arrays.asList("按正文搜索","收藏的消息","跳转到编号"),i->{
            if(i==0)prompt("搜索正文","",false,q->search(q,false));
            if(i==1)search("",true);
            if(i==2)prompt("消息编号","",false,n->{
                int k=Integer.parseInt(n)-1;
                if(k<0 || k>=history().length())throw new IllegalArgumentException("编号超出范围");
                list.setSelectionFromTop(k,0);
            });
        });
    }

    private void search(String query,boolean stars){
        List<String> items=new ArrayList<>();
        List<Integer> indices=new ArrayList<>();
        for(int i=history().length()-1;i>=0 && items.size()<500;i--){
            JSONObject m=history().optJSONObject(i);
            String body=m.optString("content");
            int at=body.indexOf(query);
            if(at<0 || stars&&!m.optBoolean("bookmarked"))continue;
            items.add("#"+(i+1)+"  "+speaker(m)+"\n"+body.substring(Math.max(0,at-16),Math.min(body.length(),at+50)));
            indices.add(i);
        }
        if(items.isEmpty()){toast("没有符合的消息");return;}
        choose("匹配结果 · 最近 "+items.size()+" 条",items,i->list.setSelectionFromTop(indices.get(i),0));
    }

    private void chapters(){
        JSONArray chapters=array(work,"chapters");
        List<String> names=new ArrayList<>();
        names.add("＋ 将当前可见的第一条设为章节");
        for(int i=0;i<chapters.length();i++)names.add(chapters.optJSONObject(i).optString("title"));
        choose("章节",names,i->{
            if(i==0){
                int index=list.getFirstVisiblePosition();
                if(history().length()==0 || index<0){toast("请先写一段正文");return;}
                prompt("章节名称","第 "+(chapters.length()+1)+" 章",false,name->{
                    chapters.put(json("id",id(),"title",name,"index",index));
                    put(work,"chapters",chapters);persist();
                });
            }else{
                JSONObject ch=chapters.getJSONObject(i-1);
                choose(ch.optString("title"),Arrays.asList("跳转","重命名","删除章节标记"),n->{
                    if(n==0)list.setSelectionFromTop(ch.optInt("index"),0);
                    if(n==1)prompt("章节名称",ch.optString("title"),false,name->{put(ch,"title",name);persist();});
                    if(n==2){chapters.remove(i-1);persist();}
                });
            }
        });
    }

    private Runnable editorBack;
    private LinearLayout editor(String title,Runnable back){
        if(composer!=null){persist();composer=null;}
        hideKeyboard();
        screen="editor";
        editorBack=back;
        header(title,back,null,null);
        return scroll();
    }

    private JSONObject group(JSONObject parent,String key){
        JSONObject child=object(parent,key);
        put(parent,key,child);
        return child;
    }

    private void saveEditor(){
        if(work!=null)persist();
        saveSettings();
    }

    private void properties(LinearLayout body,JSONObject target,Runnable refresh,String... fields){
        for(int i=0;i<fields.length;i+=2){
            String key=fields[i],title=fields[i+1];
            String value=target.optString(key);
            card(body,title,value.isEmpty()?"点击填写":value,()->prompt(title,value,!"name".equals(key),text->{
                if("name".equals(key) && text.trim().isEmpty())throw new IllegalArgumentException("名称不能为空");
                put(target,key,text);saveEditor();refresh.run();
            }));
        }
    }
    private void toggle(LinearLayout body,String title,JSONObject item,String key,boolean fallback,Runnable refresh){
        boolean enabled=item.optBoolean(key,fallback);
        switchRow(body,title,enabled,on->{put(item,key,on);saveEditor();refresh.run();});
    }

    private void number(LinearLayout body,JSONObject item,String key,String title,int fallback,int min,int max,Runnable refresh){
        String current=String.valueOf(item.optInt(key,fallback));
        card(body,title,current,()->prompt(title+"（"+min+"–"+max+"）",current,false,value->{
            int n=Integer.parseInt(value.trim());
            if(n<min||n>max)throw new IllegalArgumentException("请输入范围内的整数");
            put(item,key,n);saveEditor();refresh.run();
        }));
    }

    private void editWork(){
        LinearLayout content=editor("作品设置",this::chat);
        Runnable again=this::editWork;
        properties(content,work,again,"name","名称","subtitle","简介");
        picture(content,work,false,again);
        card(content,room()?"房间成员":"人物设定",array(work,room()?"participants":"characters").length()+" 人",this::characters);
        JSONObject book=group(work,"worldBook");
        for(String k:new String[]{"initialEntries","progressEntries"}){
            String title=k.equals("initialEntries")?"世界书":"剧情进展";
            card(content,title,array(book,k).length()+" 条",()->collection(book,k,title,again));
        }
        card(content,room()?"共享记忆":"剧情记忆","核心记忆、事实、摘要与时间线",()->memories(group(work,room()?"sharedMemory":"memory"),again));
        if(room()){
            properties(content,work,again,"basePrompt","房间设定","scenePrompt","开场场景");
            card(content,"当前场景","时间、地点、物件、待办与在场成员",this::sceneEditor);
        }
        else properties(content,work,again,"storyRules","剧情规则","openingScene","开场","currentScene","当前场景","characterPrompt","人物补充");
        properties(content,work,again,"worldPrompt","旧版世界观补充","userPersona","我的身份","otherInfo","其他说明");
        toggle(content,"使用文风",work,"styleEnabled",true,again);
        card(content,"应用文风档案",object(work,"styleInfluence").optString("name","选择文风"),this::styles);
        if(work.has("styleInfluence"))card(content,"移除已应用档案","",()->{work.remove("styleInfluence");persist();editWork();});
        properties(content,work,again,"stylePrompt","文风要求","styleExamples","文风范例");
        JSONObject conf=group(prefs,memoryKey());
        card(content,"自动记忆与上下文",!conf.optBoolean("enabled",true)?"长期记忆已关闭":
            work.optBoolean("autoSummary")?(Maintenance.tokenMode(work)?"按 Token 整理":"按消息条数整理"):"读取已有记忆 · 自动整理关闭",this::memoryOptions);
        if(room())toggle(content,"自动关系判定 · 每位发言角色额外请求一次",work,"autoJudge",false,again);
        number(content,conf,"maxOutputTokens","本模式最大输出 Token",16000,256,65536,again);
        boolean deep="enabled".equals(conf.optString("thinkingMode"));
        card(content,"本模式深度思考",deep?"已开启":"已关闭",()->{
            put(conf,"thinkingMode",deep?"disabled":"enabled");saveSettings();editWork();
        });
        if(!room())card(content,"自动构建设置","章节编号、字数与长期要求",this::autoSettings);
        else card(content,"房间类型与自定义状态","double".equals(work.optString("roomType"))?"双人房间":"群聊房间",this::customState);
    }

    private void memoryOptions(){
        LinearLayout body=editor("自动记忆与上下文",this::editWork);
        JSONObject conf=group(prefs,memoryKey()),memory=group(work,room()?"sharedMemory":"memory");
        Runnable again=this::memoryOptions;
        boolean byTokens=Maintenance.tokenMode(work);
        int cursor=memory.optInt("summarizedUntil");
        int cut=room()?Recall.roomChunk(history(),cursor,conf):Recall.chunk(history(),cursor,conf,false);
        card(body,"已整理至第 "+cursor+" 条 · 共 "+history().length()+" 条",
            "每次回复后最多整理一个片段，额外调用一次模型。自动摘要会提取事实和时间线，保留手动核心记忆。",null);
        toggle(body,"本模式使用长期记忆",conf,"enabled",true,again);
        sectionTitle(body,"当前作品");
        if(!work.has("useTokenChunks"))put(work,"useTokenChunks",byTokens);
        toggle(body,"自动整理摘要",work,"autoSummary",false,again);
        card(body,"整理方式",byTokens?"按 Token · 保留近期完整对话":"按消息条数",()->choose("整理方式",
            Arrays.asList("按 Token","按消息条数"),i->{put(work,"useTokenChunks",i==0);persist();again.run();}));
        if(!byTokens)number(body,work,"summaryInterval","每隔多少条消息整理",16,2,200,again);
        else card(body,"下一个可整理片段",cut>cursor?"第 "+(cursor+1)+" 至 "+cut+" 条":"未达到阈值，或仍在近期保留范围内",null);
        sectionTitle(body,"本模式通用 · Token 预算");
        if(room()){
            switchRow(body,"扩展房间上下文","expanded".equals(conf.optString("roomContextProfile")),on->{
                put(conf,"roomContextProfile",on?"expanded":"balanced");saveSettings();again.run();
            });
            card(body,"房间整理范围","标准模式保留约 1.6 万 Token 或 240 条消息。扩展模式按对话原文上限和 800 条消息计算。每次按完整轮次整理。",null);
        }else{
            number(body,conf,"recentTokenBudget","保留近期原文",48000,256,300000,again);
            number(body,conf,"minChunkTokens","触发整理的最少 Token",12000,128,conf.optInt("maxChunkTokens",24000),again);
        }
        number(body,conf,"maxChunkTokens","单个摘要片段的目标上限",24000,room()?256:conf.optInt("minChunkTokens",12000),120000,again);
        number(body,conf,"liveContextTokenBudget","对话原文上限",120000,512,500000,again);
        number(body,conf,"memoryContextTokenBudget","记忆引用上限",36000,256,120000,again);
        number(body,conf,"recentSegmentCount","近期摘要数",8,0,80,again);
        number(body,conf,"relevantSegmentCount","相关历史摘要数",10,0,80,again);
        number(body,conf,"nativeDepth","近期消息条数上限",room()?800:1200,1,room()?800:1200,again);
    }

    private void sceneEditor(){
        LinearLayout body=editor("当前场景",this::editWork);
        JSONObject scene=group(group(work,"experience"),"scene");
        properties(body,scene,this::sceneEditor,"time","时间","place","地点","summary","场景摘要（留空沿用开场）",
            "objects","物件","pending","未完成事项");
        sectionTitle(body,"在场成员 · 点按切换");
        for(int i=0;i<members().length();i++){
            JSONObject member=members().optJSONObject(i);
            if(member==null || !member.optBoolean("enabled",true))continue;
            card(body,member.optString("name"),Generation.present(work,member)?"在场":"离场",()->{
                JSONArray ids=new JSONArray();
                for(int j=0;j<members().length();j++){
                    JSONObject m=members().optJSONObject(j);
                    if(m!=null && (Generation.present(work,m)!=(m==member)))ids.put(m.optString("id"));
                }
                put(scene,"presentIds",ids);persist();sceneEditor();
            });
        }
    }

    private void memories(JSONObject memory,Runnable back){
        Runnable again=()->memories(memory,back);
        LinearLayout body=editor("记忆管理",back);
        String titleCore=memory.optBoolean("coreNeedsReview")?"核心记忆 · 消息已改动，确认后重新使用":"核心记忆";
        card(body,titleCore,memory.optString("core","点击填写"),()->prompt(titleCore,memory.optString("core"),true,text->{
            put(memory,"core",text);put(memory,"coreSourceEnd",0);memory.remove("coreNeedsReview");persist();again.run();
        }));
        for(String k:new String[]{"facts","segments","timeline"}){
            String title=k.equals("facts")?"事实":k.equals("segments")?"分段摘要":"时间线";
            card(body,title,array(memory,k).length()+" 条",()->collection(memory,k,title,again));
        }
    }
    private void characters(){collection(work,room()?"participants":"characters",room()?"房间成员":"人物设定",this::editWork);}
    private void styles(){collection(prefs,"styleProfiles","文风工坊",work==null?this::settings:this::editWork);}
    private boolean structured(String k){return k.endsWith("Entries") || k.equals("characters");}
    private JSONObject fieldPair(String label,String value){return json("id",id(),"label",label,"value",value);}

    private void collection(JSONObject owner,String key,String title,Runnable back){
        LinearLayout body=editor(title,back);
        JSONArray items=array(owner,key);
        Runnable again=()->collection(owner,key,title,back);
        if(key.equals("styleProfiles")){
            card(body,"导入写作档案","独立 JSON 或 Markdown、纯文本写作说明",()->startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),15));
        }
        card(body,key.equals("styleProfiles")?"＋ 新建文风档案":"＋ 新增"+title,"",()->prompt(title,"",true,text->{
            if(text.trim().isEmpty())throw new IllegalArgumentException("请填写内容");
            JSONObject item=json("id",id(),"createdAt",System.currentTimeMillis(),"enabled",true,"status","active");
            if(structured(key)){
                put(item,"fields",new JSONArray().put(fieldPair(key.equals("characters")?"角色名称":"名称",text)).put(fieldPair("内容","")));
                put(item,"knowledgeScope","public");put(item,"activationMode","always");
            }else if(key.equals("examples")){put(item,"text",text);put(item,"scene","通用");put(item,"approved",false);}
            else if(key.equals("feedback")){put(item,"note",text);put(item,"category","表达偏好");}
            else put(item,key.equals("segments")?"summary":key.equals("facts")?"text":key.equals("timeline")?"after":"name",text);
            if(key.equals("participants")){
                JSONArray ids=object(object(work,"experience"),"scene").optJSONArray("presentIds");
                if(ids!=null)ids.put(item.optString("id"));
            }
            items.put(item);put(owner,key,items);saveEditor();
            detail(items,items.length()-1,key,title,again);
        }));
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item==null)continue;
            int index=i;
            String text=structured(key)?Generation.fields(item):item.optString("name",item.optString("text",item.optString("summary",item.optString("after"))));
            boolean stale=item.optBoolean("invalidated")||!"active".equals(item.optString("status","active"));
            if(key.equals("feedback"))text=item.optString("note",item.optString("replacement"));
            if(key.equals("examples"))text=(item.optBoolean("approved")?"已认可 · ":"待审核 · ")+text;
            card(body,"#"+(i+1)+(stale?"  已失效":item.optBoolean("enabled",true)?"":"  已停用"),text,()->detail(items,index,key,title,again));
        }
    }

    private void detail(JSONArray items,int index,String key,String title,Runnable back){
        JSONObject item=items.optJSONObject(index);
        Runnable again=()->detail(items,index,key,title,back);
        LinearLayout body=editor(title,back);
        if(structured(key)){
            JSONArray fields=array(item,"fields");
            for(int i=0;i<fields.length();i++){
                int pos=i;
                JSONObject f=fields.optJSONObject(i);
                if(f==null)continue;
                String name=f.optString("label");
                card(body,name,f.optString("value","点击填写"),()->prompt(name,f.optString("value"),true,t->{
                    put(f,"value",t);persist();again.run();
                }));
                body.getChildAt(body.getChildCount()-1).setOnLongClickListener(v->{
                    choose(name,Arrays.asList("重命名","删除栏位"),n->{
                        if(n==0)prompt("栏位名称",name,false,t->{put(f,"label",t);persist();again.run();});
                        else confirm("删除栏位",name,()->{fields.remove(pos);persist();again.run();});
                    });return true;
                });
            }
            card(body,"＋ 自定义栏位","长按已有栏位可重命名或删除",()->prompt("栏位名称","",false,t->{
                fields.put(fieldPair(t,""));put(item,"fields",fields);persist();again.run();
            }));
            if(key.endsWith("Entries")){
                List<String> words=new ArrayList<>();
                JSONArray keys=array(item,"keywords");
                for(int i=0;i<keys.length();i++)words.add(keys.optString(i));
                String joined=android.text.TextUtils.join("，",words);
                card(body,"触发词",joined.isEmpty()?"始终生效":joined,()->prompt("逗号分隔，留空则常驻",joined,false,t->{
                    JSONArray result=new JSONArray();
                    for(String word:t.split("[,，]"))if(!word.trim().isEmpty())result.put(word.trim());
                    put(item,"keywords",result);put(item,"activationMode",result.length()==0?"always":"keywords");persist();again.run();
                }));
                if(room())card(body,"知情范围",item.optString("knowledgeScope","public").equals("public")?"公开":"指定角色",()->scope(item,again));
            }
        }else if(key.equals("participants")){
            picture(body,item,true,again);
            properties(body,item,again,"name","姓名","personaPrompt","人物设定","publicProfile","公开资料","appearance","外貌",
                "speakingStyle","说话风格","knowledgeBoundary","认知边界","privateGoal","私密目标","currentState","当前状态",
                "relationships","关系","dialogueExamples","对话范例","growthNotes","成长记录");
            card(body,"个人记忆","仅当前角色使用",()->memories(group(group(work,"characterMemories"),item.optString("id")),again));
            card(body,"关系与成长","熟悉、信任、好感及人物边界",()->relationship(item,again));
        }else if(key.equals("styleProfiles")){
            studio(body,items,index,item,again,back);
        }else if(key.equals("examples")){
            properties(body,item,again,"scene","适用场景","text","示范文本","reason","理由");
            toggle(body,"认可此范例并用于写作",item,"approved",false,again);
        }else if(key.equals("feedback")){
            properties(body,item,again,"category","类别","note","反馈意见","replacement","认可的改写");
        }else if(key.equals("factors")){
            properties(body,item,again,"name","名称","instruction","执行指令","description","描述","principle","原理");
            listField(body,"适用场景",item,"scenes",again);
        }else if(key.equals("facts")){
            properties(body,item,again,"subject","主体","attribute","属性","text","事实内容","category","类别");
            toggle(body,"锁定事实",item,"locked",false,again);
            number(body,item,"importance","重要程度",3,1,5,again);
        }
        else if(key.equals("segments"))properties(body,item,again,"summary","摘要");
        else properties(body,item,again,"subject","主体","before","此前","after","现在");
        if(item.optBoolean("invalidated")||!"active".equals(item.optString("status","active"))){
            card(body,"已失效 · 不参与生成","核对内容后，可另存为手动条目。原记录会保留。",()->
                confirm("另存为手动条目","副本将脱离原消息来源并重新参与生成，保留原有知情范围。",()->{
                    JSONObject fresh=Library.copy(item);
                    for(String k:new String[]{"invalidated","invalidatedAtIndex","sourceStartIndex","sourceEndIndex","startIndex",
                        "endIndex","origin","nativeAuto","validUntilIndex"})fresh.remove(k);
                    put(fresh,"id",id());put(fresh,"createdAt",System.currentTimeMillis());
                    put(fresh,"status","active");put(fresh,"enabled",true);
                    items.put(fresh);saveEditor();back.run();
                }));
        }else if(!Arrays.asList("styleProfiles","feedback","examples").contains(key))toggle(body,"启用",item,"enabled",true,again);
        card(body,"删除此项","",()->confirm("删除此项","删除后无法恢复",()->{items.remove(index);saveEditor();back.run();}));
    }

    private void studio(LinearLayout body,JSONArray profiles,int index,JSONObject profile,Runnable again,Runnable back){
        JSONObject analysis=group(profile,"analysis"),skill=group(profile,"skill");
        String sample=profile.optString("sourceText");
        JSONObject stats=Craft.stats(sample);
        int strength=profile.optInt("strength",70);
        sectionTitle(body,profile.optString("name","文风工坊")+"   ·   "+model());
        if(work!=null){
            Button apply=button("应用到「"+work.optString("name")+"」",()->{
                put(work,"styleInfluence",Craft.applied(profile,history().length()));put(work,"styleEnabled",true);
                persist();editWork();toast("已保存独立文风副本");
            });
            primary(apply);body.addView(apply,new LinearLayout.LayoutParams(-1,-2));
        }
        sectionTitle(body,"01    样文与分析");
        properties(body,profile,again,"name","档案名","sourceText","样本文本","sourceNotes","分析重点");
        card(body,"分析样文并提取写法",stats.optInt("characters")+" 字  ·  "+stats.optInt("paragraphs")+" 段  ·  平均句长 "+stats.optInt("averageSentence")+" 字",()->{
            if(sample.trim().length()<200||sample.length()>30000){error("样文需为 200 至 30,000 个字符。");return;}
            String task="【作者要求】\n"+profile.optString("sourceNotes")+"\n【本地统计】\n"+stats+"\n【样文】\n"+sample;
            confirm("分析样文","将样文与分析重点发送给 "+model()+"，消耗一次请求。原有手动规则会保留。",()->
                studioRequest("分析样文",Prompts.ANALYZE,task,10000,answer->{
                    JSONObject candidate=Craft.analysis(profile,answer);
                    JSONObject parsed=object(candidate,"analysis");
                    confirm("采用分析结果？",parsed.optString("summary")+"\n"+array(parsed,"factors").length()+" 项因子 · "+
                        array(parsed,"examples").length()+" 条待审核范例。将替换原分析及重置基线。",()->{
                        try{profiles.put(index,candidate);saveSettings();again.run();}catch(JSONException e){error(e.getMessage());}
                    });
                }));
        });
        if(!analysis.optString("confidenceNotes").isEmpty())card(body,"样本覆盖范围",analysis.optString("confidenceNotes"),null);
        sectionTitle(body,"02    写作方法");
        String grade=strength==0?"关闭":new String[]{"点缀","融合","主参考","主导","完整采用"}[Craft.level(strength)];
        meter(body,grade,strength);
        number(body,profile,"strength","调整影响强度",70,0,100,again);
        properties(body,analysis,again,"summary","写法概述");
        properties(body,profile,again,"anchor","语感锚点");
        card(body,"文风因子",array(analysis,"factors").length()+" 条 · 按场景匹配",()->collection(analysis,"factors","文风因子",again));
        card(body,"十项写作规则","分段、句式、标点、对白、视角、情绪、用词、描写、幽默与转场",()->writingRules(skill,again));
        properties(body,skill,again,"userInstructions","作者写作要求","manual","手动写作说明");
        listField(body,"避免的写法",analysis,"avoidances",again);
        listField(body,"自然度检查",analysis,"naturalnessChecks",again);
        card(body,"范例审核",array(analysis,"examples").length()+" 条 · 只有认可的范例参与写作",()->collection(analysis,"examples","范例",again));
        sectionTitle(body,"03    试写与反馈");
        card(body,"查看实际文风提示词","按试写场景计算，应用时会重新匹配当前对话",()->{
            String compiled=Craft.compile(profile,profile.optString("previewRequest"));
            showLongText("提示词 · "+compiled.length()+" 字",compiled.isEmpty()?"档案已关闭":compiled);
        });
        card(body,"独立试写与 A/B 对照","不读取作品历史，不写入剧情。A 使用基础写法，B 使用本档案。",()->practice(profile,again));
        if(!profile.optString("previewText").isEmpty()){
            card(body,"最近试写 · 查看全文",profile.optString("previewText"),()->showLongText("试写结果",profile.optString("previewText")));
            card(body,"按意见润色试写","确认后将保存认可的改写，作为后续反馈。",()->prompt("润色意见","",true,note->{
                String original=profile.optString("previewText");
                studioRequest("润色试写","只润色文字，不改变情节，输出完整成稿。\n"+Craft.compile(profile,note),
                    "要求："+note+"\n原稿：\n"+original,8000,result->prompt("确认采用，可直接修改",result,true,accepted->{
                        if(accepted.trim().isEmpty())throw new IllegalArgumentException("请填写正文");
                        put(profile,"feedback",array(profile,"feedback").put(json("id",id(),"category","试写修订","note",note,
                            "replacement",Craft.shortText(accepted,1200),"createdAt",System.currentTimeMillis())));
                        put(profile,"previewText",accepted);saveSettings();again.run();
                    }));
            }));
        }
        card(body,"反馈记录",array(profile,"feedback").length()+" 条 · 最近四条参与表达调整",()->collection(profile,"feedback","反馈",again));
        sectionTitle(body,"04    档案管理");
        card(body,"复制档案","另存一份用于不同写法的比较",()->{
            JSONObject clone=Library.copy(profile);put(clone,"id",id());put(clone,"name",profile.optString("name")+" · 副本");
            profiles.put(clone);saveSettings();back.run();
        });
        if(profile.optJSONObject("baseline")!=null)card(body,"恢复分析基线","重置因子、写作说明与反馈，作品中已应用的副本不变。",()->
            confirm("恢复基线","当前档案的手动修改将被覆盖，建议先复制档案。",()->{
                JSONObject baseline=Library.copy(object(profile,"baseline"));
                for(String k:new String[]{"name","strength","anchor","anchorMode","analysis","feedback","skill"})
                    if(baseline.has(k))put(profile,k,baseline.opt(k));
                saveSettings();again.run();
            }));
        card(body,"导出文风档案","保存独立 JSON，包含样文和反馈。",()->{
            exportProfile=Library.copy(profile);
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE,"Starlight-style-"+System.currentTimeMillis()+".json"),16);
        });
    }
    private JSONObject exportProfile;
    private void writingRules(JSONObject skill,Runnable back){
        LinearLayout body=editor("十项写作规则",back);
        JSONArray rules=Craft.rules(skill);put(skill,"rules",rules);
        for(int i=0;i<rules.length();i++){
            JSONObject rule=rules.optJSONObject(i);
            String title=rule.optString("name");
            card(body,title,rule.optString("method").isEmpty()?"点击设置方法和边界":rule.optString("method"),()->{
                Runnable again=()->writingRules(skill,back);
                LinearLayout detail=editor(title,again);
                if(!rule.optString("observation").isEmpty())card(detail,"样文观察",rule.optString("observation"),null);
                properties(detail,rule,()->{put(rule,"origin","user");saveSettings();again.run();},"method","执行方法","whenNot","不适用情况");
                listField(detail,"适用场景",rule,"scenes",()->{put(rule,"origin","user");saveSettings();again.run();});
            });
        }
    }
    private void practice(JSONObject profile,Runnable again){
        prompt("独立试写场景",profile.optString("previewRequest"),true,t->{
            if(t.trim().isEmpty())throw new IllegalArgumentException("请输入场景");
            choose("试写方式",Arrays.asList("使用文风档案 · 1 次请求","A/B 对照 · 2 次请求"),i->{
                put(profile,"previewRequest",t);saveSettings();
                String system="按要求完成独立试写，直接输出正文。";
                Action<String> second=first->studioRequest("档案试写",system+"\n"+Craft.compile(profile,t),t,6000,result->{
                    put(profile,"previewText",result);put(profile,"comparison",first);saveSettings();again.run();
                    showLongText("独立试写",first.isEmpty()?result:"A · 基础写法\n\n"+first+"\n\nB · 当前文风\n\n"+result);
                });
                if(i==1)studioRequest("基础试写",system,t,6000,second);else second.run("");
            });
        });
    }
    private void showLongText(String title,String text){
        TextView output=label(text,16,ink);output.setTextIsSelectable(true);pad(output,18,14);
        ScrollView scroll=new ScrollView(this);scroll.addView(output);
        new Sheet(this).setTitle(title).setView(scroll).setPositiveButton("关闭",null)
            .setNeutralButton("复制", (d,i)->copy(text)).show();
    }
    private void studioRequest(String title,String system,String input,int limit,Action<String> done){
        if(job!=null)return;
        String selected=model(),token=key();
        if(token.isEmpty()){error("请先到「我的」填写 "+Generation.provider(selected)+" 密钥");return;}
        JSONObject request;
        try{request=Generation.request(selected,system,new JSONArray().put(json("role","user","content",input)),limit,false);}
        catch(Exception e){error(e.getMessage());return;}
        Generation active=new Generation();job=active;
        TextView output=label("等待 "+selected+" 回复…",15,ink);pad(output,20,16);output.setMaxLines(12);
        Sheet dialog=new Sheet(this).setTitle(title).setView(output).setCancelable(false)
            .setNegativeButton("停止",(d,i)->active.cancel()).show();
        network.execute(()->{
            String failure=null;
            try{active.run(selected,token,request,text->ui.post(()->{
                if(job==active&&!isDestroyed())output.setText("已收到 "+text.length()+" 字\n\n"+text.substring(Math.max(0,text.length()-330)));
            }));}catch(Exception e){failure=e.toString();}
            final String problem=failure;
            ui.post(()->{
                if(isDestroyed()||job!=active)return;
                job=null;dialog.dismiss();
                if(problem!=null||active.cancelled()){
                    if(problem!=null)error(problem);
                    if(!active.text().isEmpty())showLongText("未完成 · 可复制，未应用",active.text());
                    return;
                }
                try{done.run(active.text());}catch(Exception e){error(e.getMessage());}
            });
        });
    }

    private void scope(JSONObject item,Runnable again){
        choose("知情范围",Arrays.asList("公开","指定角色"),index->{
            if(index==0){put(item,"knowledgeScope","public");persist();again.run();return;}
            String[] names=new String[members().length()];
            boolean[] checked=new boolean[names.length];
            JSONArray old=array(item,"characterIds");
            for(int i=0;i<names.length;i++){
                JSONObject m=members().getJSONObject(i);names[i]=m.optString("name");
                for(int n=0;n<old.length();n++)if(old.optString(n).equals(m.optString("id")))checked[i]=true;
            }
            new Sheet(this).setTitle("知情角色").setMultiChoiceItems(names,checked,(d,i,v)->checked[i]=v)
                .setPositiveButton("保存",(d,b)->{
                    JSONArray ids=new JSONArray();
                    for(int i=0;i<names.length;i++)if(checked[i])ids.put(members().optJSONObject(i).optString("id"));
                    put(item,"knowledgeScope","private");put(item,"characterIds",ids);persist();again.run();
                }).setNegativeButton("取消",null).show();
        });
    }

    private void inspiration(int end){
        String preference=room()?"":Craft.inspiration(work);
        prompt("下一步想突出什么？可留空","",true,topic->generate(end,
            "根据当前冲突提出三个有明显差异的具体后续走向，按行返回，每行一个走向，不写正文。\n作者意图："+topic,result->{
                List<String> ideas=new ArrayList<>();
                for(String line:result.split("\n"))if(!line.trim().isEmpty())ideas.add(line.trim());
                if(ideas.isEmpty())return;
                choose("选择方向",ideas,choice->{
                    String direction=ideas.get(choice);
                    choose("使用这个方向",Arrays.asList("编辑并追加到输入框","扩写为完整创作要求 · 额外一次请求"),mode->{
                        if(mode==0)prompt("编辑构思",direction,true,t->composer.append(t));
                        else generate(end,"将下列构思扩成可直接使用的作者创作指令，明确人物动机、场景变化、对白重点与结尾。只给指令，不生成正文。"+
                            "\n"+preference+"\n"+topic+"\n"+direction,answer->prompt("编辑并追加到输入框",answer,true,t->{
                                composer.append(t);put(work,"suggestedDraft",composer.getText().toString());
                            }));
                    });
                });
            }));
    }

    private void tools(){
        List<String> options=new ArrayList<>(Arrays.asList("中断草稿","整理核心记忆","提取剧情进展","生成文风因子","构思下一步","润色最后一条回复","查看本轮设定"));
        if(room())options.addAll(Arrays.asList("添加旁白","生成场景旁白","依次发言"));
        else options.add("自动构建下一章");
        int extra=options.size();
        options.addAll(Arrays.asList("导出正文 TXT","补全世界书","生成人物设定","常用文本"));
        choose("创作工具",options,i->{
            int end=history().length();
            if(i==extra){
                Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain").putExtra(Intent.EXTRA_TITLE,work.optString("name")+".txt");
                startActivityForResult(intent,12);return;
            }
            if(i==extra+1 || i==extra+2){assist(i==extra+1);return;}
            if(i==extra+3){
                List<String> snippets=new ArrayList<>();
                for(JSONArray texts:new JSONArray[]{array(work,"snippets"),array(prefs,"commonSnippets")})
                    for(int n=0;n<texts.length();n++)snippets.add(texts.optString(n));
                if(snippets.isEmpty()){toast("尚无常用文本");return;}
                choose("插入常用文本",snippets,n->composer.append(snippets.get(n)));return;
            }
            if(i==0){
                JSONArray drafts=array(work,"nativeDrafts");
                JSONObject imported=work.optJSONObject("incompleteDraft");
                List<String> names=new ArrayList<>(),values=new ArrayList<>();
                if(imported!=null)values.add(imported.optString("content",imported.optString("text")));
                for(int n=drafts.length()-1;n>=0;n--)values.add(drafts.getJSONObject(n).optString("content"));
                for(String value:values)names.add(value.substring(0,Math.min(60,value.length())));
                if(names.isEmpty()){toast("没有中断草稿");return;}
                choose("中断草稿",names,n->prompt("确认后追加到输入框",values.get(n),true,t->composer.append(t)));
            }
            if(i==1){
                JSONObject memory=room()?group(group(work,"characterMemories"),actorId):group(work,"memory");
                generate(end,"整理已有核心记忆并合并最近发生的事实，保留重要约束、关系和冲突。只输出新版核心记忆。",r->
                    prompt(room()?"更新当前角色个人记忆":"更新核心记忆",r,true,t->{
                        put(memory,"core",t);put(memory,"coreSourceEnd",end);memory.remove("coreNeedsReview");persist();
                    }));
            }
            if(i==2)generate(end,"提取本轮新增的、确定发生的剧情进展。只输出简短客观的事件记录。",r->
                prompt(room()?"保存为当前角色私密进展":"确认剧情进展",r,true,t->{
                    JSONObject book=group(work,"worldBook");
                    JSONArray entries=array(book,"progressEntries");
                    JSONObject entry=json("id",id(),"fields",new JSONArray().put(fieldPair("进展",t)),"enabled",true,
                        "knowledgeScope",room()?"private":"public","status","active","activationMode","always");
                    if(room())put(entry,"characterIds",new JSONArray().put(actorId));
                    if(end>0)put(entry,"sourceEndIndex",end-1);
                    put(book,"progressEntries",entries.put(entry));persist();
                }));
            if(i==3)prompt("粘贴需要分析的样文","",true,sample->{
                if(sample.trim().isEmpty())throw new IllegalArgumentException("请先填写样文");
                generate(0,"仅分析下列样文的叙事视角、句法、节奏、对白、意象等文风因子。每行写一条可执行的写作指令，不带序号，不复述情节。\n"+sample,r->
                    prompt("确认文风因子并应用",r,true,t->{
                        JSONArray factors=new JSONArray();
                        for(String line:t.split("\n"))if(!line.trim().isEmpty())factors.put(json("id",id(),"name","因子 "+(factors.length()+1),"instruction",line.trim()));
                        if(factors.length()==0)throw new IllegalArgumentException("文风因子不能为空");
                        JSONObject profile=json("id",id(),"name",work.optString("name")+" · 样文","strength",80,"analysis",json("factors",factors));
                        put(work,"styleInfluence",put(Library.copy(profile),"sourceProfileId",profile.optString("id")));
                        put(work,"styleEnabled",true);
                        put(profile,"sourceText",sample);
                        put(prefs,"styleProfiles",array(prefs,"styleProfiles").put(profile));saveEditor();
                    }));
            });
            if(i==4)inspiration(end);
            if(i==5){
                JSONObject last=history().optJSONObject(end-1);
                if(last==null||!"assistant".equals(last.optString("role"))){toast("最后一条需要是模型回复");return;}
                prompt("润色要求","保留情节和视角，改善文字节奏",true,t->generate(end,"重写上一条回复，只输出成稿。要求："+t,r->
                    prompt("确认替换原文",r,true,value->{revise(last,value);dirty(end-1);persist();adapter.notifyDataSetChanged();})));
            }
            if(i==6){
                String previewText=Generation.instructions(work,prefs,room(),actor(actorId),Generation.query(history(),end,composer.getText().toString()));
                new Sheet(this).setTitle("设定预览 · 不含聊天记录").setMessage(previewText).setPositiveButton("关闭",null).show();
            }
            if(i==7 && room())prompt("场景旁白","",true,t->{if(!t.trim().isEmpty())append(message("system",t));});
            if(i==7 && !room())prompt("下一章要求",composer.getText().toString(),true,t->{
                JSONArray marks=array(work,"chapters");
                JSONObject auto=group(work,"autoBuild"),config=group(auto,"settings");
                int number=auto.optInt("nextNumber",marks.length()+1);
                generate(end,"撰写第 "+number+" 章，第一行写章名，然后输出完整正文。\n目标字数 "+config.optInt("targetMin",2000)+" 至 "+config.optInt("targetMax",3000)+
                    "\n"+config.optString("styleNote")+"\n"+config.optString("notes")+"\n"+config.optString("nextNote")+"\n"+t,r->{
                    String first=r.split("\n",2)[0];
                    String chapter=id();
                    put(work,"chapters",marks.put(json("id",chapter,"title",first.substring(0,Math.min(first.length(),120)),"index",end,"chapterNumber",number)));
                    put(auto,"nextNumber",number+1);put(auto,"initialized",true);put(auto,"mode","awaiting");put(config,"nextNote","");
                    append(put(put(message("assistant",r),"chapterId",chapter),"chapterNumber",number));
                    maintain(()->{});
                });
            });
            if(i==8)generate(end,"仅描写可公开观察的环境变化，不含私密信息和心理活动。",r->prompt("确认公开旁白",r,true,t->append(message("system",t))));
            if(i==9){
                ArrayDeque<String> order=new ArrayDeque<>();
                for(int n=0;n<members().length();n++){
                    JSONObject m=members().getJSONObject(n);
                    if(Generation.present(work,m))order.add(m.getString("id"));
                }
                if(order.isEmpty()){if(members().length()>0)sceneEditor();else characters();return;}
                confirm("依次发言","将按成员顺序发出 "+order.size()+" 次模型请求，使用已发送的消息。",()->round(order));
            }
        });
    }
    private void customState(){
        Runnable again=this::customState;
        LinearLayout body=editor("房间类型与状态",this::editWork);
        boolean two="double".equals(work.optString("roomType"));
        card(body,"房间类型",two?"双人":"群聊",()->choose("房间类型",Arrays.asList("双人","群聊"),i->{
            if(i==0 && members().length()!=1)throw new IllegalArgumentException("双人模式需要恰好一位角色");
            put(work,"roomType",i==0?"double":"group");persist();again.run();
        }));
        if(!two)return;
        card(body,"关系事件与条件",array(work,"relationshipEvents").length()+" 个节点",()->rules(false));
        toggle(body,"自定义状态",work,"customStateEnabled",false,again);
        JSONObject config=group(work,"customStateSettings");
        properties(body,config,again,"name","状态名称","definition","定义（更改后从初始值重新计算）");
        number(body,config,"initialValue","初始值",0,0,100,again);
        number(body,config,"interval","每隔多少条消息更新",10,1,1000,again);
        number(body,config,"points","每次增加",1,1,10,again);
        number(body,config,"nearAt","接近阈值",80,1,99,again);
        properties(body,config,again,"near","接近阈值时的表现");
        JSONObject peak=group(config,"peak");
        properties(body,peak,again,"reaction","达到 100 时的表现");
        listField(body,"峰值完成条件",peak,"conditions",again);
        number(body,peak,"fallback","条件全部满足后回落至",40,0,99,again);
        card(body,"分阶段增长规则","按顺序采用第一条满足关系门槛的规则",()->rules(true));
        if(RoomState.active(work)){
            String value=RoomState.current(work).optString("value");
            meter(body,config.optString("name"),RoomState.current(work).optInt("value"));
            card(body,"当前状态",value,()->prompt("当前值 0 至 100",value,false,t->{
                int n=Integer.parseInt(t);
                if(n<0||n>100)throw new IllegalArgumentException("请输入 0 至 100");
                RoomState.update(work,null,n);persist();again.run();
            }));
        }
    }

    private static final String[] DIMENSIONS={"familiarity","trust","affection","customState"};
    private static final String[] DIM_LABELS={"熟悉","信任","好感","自定义状态"};
    private void listField(LinearLayout body,String title,JSONObject owner,String key,Runnable again){
        StringBuilder text=new StringBuilder();
        JSONArray values=array(owner,key);
        for(int i=0;i<values.length();i++)text.append(values.optString(i)).append('\n');
        String old=text.toString().trim();
        card(body,title,old.isEmpty()?"每行一项":old,()->prompt(title+" · 每行一项",old,true,t->{
            JSONArray rows=new JSONArray();
            for(String s:t.split("\n"))if(!s.trim().isEmpty())rows.put(s.trim());
            put(owner,key,rows);saveEditor();again.run();
        }));
    }

    private void rules(boolean growth){
        JSONObject owner=growth?group(work,"customStateSettings"):work;
        String key=growth?"rules":"relationshipEvents";
        JSONArray rows=array(owner,key);
        LinearLayout body=editor(growth?"分阶段增长规则":"关系事件",this::customState);
        String prop=growth?"name":"description";
        card(body,"＋ 新增"+(growth?"规则":"事件"),"至少设置一项门槛。所有已填门槛需同时达到。",()->prompt("名称或描述","",true,t->{
            if(t.trim().isEmpty())throw new IllegalArgumentException("请填写内容");
            rows.put(json("id",id(),prop,t));put(owner,key,rows);persist();ruleDetail(growth,rows,rows.length()-1);
        }));
        if(!growth&&members().length()>0){
            String ready=Maintenance.events(work,members().optJSONObject(0).optString("id"));
            if(!ready.isEmpty())card(body,"已达到的节点",ready,null);
        }
        for(int i=0;i<rows.length();i++){
            int pos=i;
            JSONObject row=rows.optJSONObject(i);if(row==null)continue;
            card(body,"#"+(i+1),row.optString(prop),()->ruleDetail(growth,rows,pos));
        }
    }
    private void ruleDetail(boolean growth,JSONArray rows,int pos){
        JSONObject entry=rows.optJSONObject(pos),thresholds=group(entry,"thresholds");
        Runnable back=()->rules(growth),again=()->ruleDetail(growth,rows,pos);
        LinearLayout body=editor(growth?"编辑增长规则":"编辑关系事件",back);
        if(growth)properties(body,entry,again,"name","规则名");
        else properties(body,entry,again,"description","事件描述","condition","附加条件 · 需判定已满足");
        for(int i=0;i<(growth?3:4);i++){
            String k=DIMENSIONS[i],label=DIM_LABELS[i]+"门槛";
            card(body,label,thresholds.optString(k,"不限"),()->prompt(label+" 0–100，留空不限",thresholds.optString(k),false,v->{
                if(v.trim().isEmpty())thresholds.remove(k);
                else{int n=Integer.parseInt(v.trim());if(n<0||n>100)throw new IllegalArgumentException("请输入 0 至 100");put(thresholds,k,n);}
                persist();again.run();
            }));
        }
        if(growth){
            JSONObject config=object(work,"customStateSettings");
            number(body,entry,"interval","间隔条数",config.optInt("interval",10),1,1000,again);
            number(body,entry,"points","增长量",config.optInt("points",1),1,10,again);
            number(body,entry,"fallback","回落值",object(config,"peak").optInt("fallback",40),0,99,again);
            if(pos>0)card(body,"向上移动","优先使用排序靠前的规则",()->{
                try{rows.put(pos,rows.get(pos-1));rows.put(pos-1,entry);persist();back.run();}
                catch(JSONException e){error(e.getMessage());}
            });
        }
        card(body,"删除","",()->confirm("确认删除","删除后无法恢复。",()->{rows.remove(pos);persist();back.run();}));
    }
    private void scoring(JSONObject policy,Runnable back){
        LinearLayout body=editor("计分规则",back);
        JSONObject scoring=group(policy,"scoring");
        Runnable again=()->scoring(policy,back);
        boolean custom="custom".equals(scoring.optString("mode"));
        switchRow(body,"自定义计分",custom,on->{
            put(scoring,"mode",on?"custom":"standard");persist();again.run();
        });
        if(custom)properties(body,scoring,again,"rules","作者计分规则");
        else card(body,"标准判定","需要用户原文作为依据。同一场景不重复计分。熟悉最多增加 1，信任最多增加 2，好感通常最多增加 1，各项最多减少 3。",null);
        for(int i=0;i<3;i++){
            sectionTitle(body,DIM_LABELS[i]);
            String key=DIMENSIONS[i];
            properties(body,group(group(policy,"criteria"),key),again,"increase","增加条件","decrease","减少条件","steady","保持不变");
            if(custom){
                JSONObject limits=group(group(scoring,"limits"),key);
                number(body,limits,"gain","单次增加上限",100,0,100,again);
                number(body,limits,"loss","单次减少上限",100,0,100,again);
            }
        }
    }
    private void audit(JSONObject member,Runnable back){
        LinearLayout body=editor("关系变化",back);
        JSONObject exp=object(work,"experience"),state=object(object(exp,"relations"),member.optString("id"));
        for(int i=0;i<3;i++)if(state.has(DIMENSIONS[i]))meter(body,DIM_LABELS[i],state.optInt(DIMENSIONS[i]));
        JSONArray log=array(exp,"nativeJudgements");
        String id=member.optString("id");
        int shown=0;
        for(int n=log.length()-1;n>=0&&shown<100;n--){
            JSONObject e=log.optJSONObject(n);if(e==null||!id.equals(e.optString("member")))continue;
            StringBuilder heading=new StringBuilder();
            for(int i=0;i<3;i++){
                String key=DIMENSIONS[i];
                int diff=object(e,"after").optInt(key)-object(e,"before").optInt(key);
                if(e.has("after")&&diff!=0)heading.append(DIM_LABELS[i]).append(diff>0?" +":" ").append(diff).append("  ");
            }
            String detail=e.optString("reason")+"\n「"+e.optString("quote",e.optString("evidence"))+"」";
            card(body,heading.length()==0?"已核对":heading.toString(),detail,()->new Sheet(this).setTitle("判定依据").setMessage(detail).setPositiveButton("关闭",null).show());
            shown++;
        }
        if(shown==0)card(body,"尚无原生判定记录","房间开启自动关系判定后，满足依据要求的变化会显示在这里。",null);
    }

    private void autoSettings(){
        LinearLayout body=editor("自动构建",this::editWork);
        JSONObject auto=group(work,"autoBuild"),settings=group(auto,"settings");
        Runnable again=this::autoSettings;
        number(body,auto,"nextNumber","下一章序号",array(work,"chapters").length()+1,1,1000000,again);
        number(body,settings,"targetMin","目标最少字数",2000,1,60000,again);
        number(body,settings,"targetMax","目标最多字数",3000,1,60000,again);
        properties(body,settings,again,"styleNote","写法","notes","长期要求","nextNote","下章专属要求");
    }

    private void relationship(JSONObject member,Runnable back){
        LinearLayout body=editor("关系与成长",back);
        JSONObject state=group(group(group(work,"experience"),"relations"),member.optString("id"));
        JSONObject policy=group(member,"relationshipPolicy");
        Runnable again=()->relationship(member,back);
        toggle(body,"允许此角色参与关系判定",policy,"enabled",true,again);
        card(body,"计分规则与单次上限","custom".equals(object(policy,"scoring").optString("mode"))?"自定义":"标准",()->scoring(policy,again));
        card(body,"关系变化记录","查看各次变化的依据和原文",()->audit(member,again));
        properties(body,policy,again,"baseline","关系基础","preferences","偏好","boundaries","边界","conditions","变化条件");
        for(String key:new String[]{"familiarity","trust","affection"}){
            String title=key.equals("familiarity")?"熟悉":key.equals("trust")?"信任":"好感";
            card(body,title,state.optString(key,"尚未设定"),()->prompt(title+"（0–100）",state.optString(key),false,t->{
                int score=Integer.parseInt(t);
                if(score<0||score>100)throw new IllegalArgumentException("请输入 0 至 100");
                put(state,key,score);put(state,"known",true);
                JSONArray dimensions=array(state,"knownDimensions");
                boolean found=false;
                for(int i=0;i<dimensions.length();i++)if(dimensions.optString(i).equals(key))found=true;
                if(!found)put(state,"knownDimensions",dimensions.put(key));
                persist();again.run();
            }));
        }
        properties(body,state,again,"emotion","当前情绪","reason","变化原因");
    }

    private void assist(boolean world){
        String title=world?"世界书条目":"人物";
        prompt(title+"名称","",false,name->{
            if(name.trim().isEmpty())throw new IllegalArgumentException("请输入名称");
            prompt("补充要求","",true,notes->{
                String task="为"+title+"「"+name+"」撰写详细设定，避免与已有内容冲突，只返回设定正文。"+notes;
                generate(history().length(),task,r->prompt("确认新增"+title,r,true,text->{
                    String key=world?"initialEntries":room()?"participants":"characters";
                    JSONObject owner=world?group(work,"worldBook"):work;
                    JSONObject item=json("id",id(),"enabled",true,"status","active");
                    if(room()&&!world){
                        put(item,"name",name);put(item,"personaPrompt",text);
                        JSONArray ids=object(object(work,"experience"),"scene").optJSONArray("presentIds");
                        if(ids!=null)ids.put(item.optString("id"));
                    }else{
                        put(item,"fields",new JSONArray().put(fieldPair(world?"名称":"角色名称",name)).put(fieldPair("设定",text)));
                        if(room()){
                            put(item,"knowledgeScope","private");put(item,"characterIds",new JSONArray().put(actorId));
                        }
                    }
                    put(owner,key,array(owner,key).put(item));persist();toast("已新增"+title);
                }));
            });
        });
    }

    private void round(ArrayDeque<String> order){
        if(order.isEmpty())return;
        actorId=order.removeFirst();
        persist();chat();
        generate(history().length(),"",r->{append(message("assistant",r));maintain(()->round(order));});
    }


}
