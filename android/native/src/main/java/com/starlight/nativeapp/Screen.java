package com.starlight.nativeapp;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.drawable.*;
import android.view.animation.PathInterpolator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;


import android.widget.*;

import java.util.List;

abstract class Screen extends Activity {
    int background, surface, ink, muted, accent, soft, danger, line;
    private final PathInterpolator ease=new PathInterpolator(.2f,0,.1f,1);
    private int lastTab=-1;
    private boolean opening;
    boolean dark;
    LinearLayout page;
    private LinearLayout frame;
    private View dock;
    private int safeBottom,dockBase;
    private boolean returning;
    private String previousTitle="";
    private ScrollView scrolling;
    private int restoreY;

    @Override protected void onCreate(Bundle saved) {
        dark = getSharedPreferences("display",MODE_PRIVATE).getBoolean("dark",false);
        setTheme(dark ? R.style.StarlightNight : R.style.StarlightDay);
        super.onCreate(saved);
        background = dark ? 0xff140e20 : 0xfff7f4fd;
        surface = dark ? 0xff241a34 : 0xffffffff;
        ink = dark ? 0xfff7f1ff : 0xff241633;
        muted = dark ? 0xffc1afcf : 0xff685976;
        accent = dark ? 0xffd197ff : 0xff7822c8;
        soft = dark ? 0xff41205f : 0xfff1e4ff;
        line = dark ? 0xff433153 : 0xffe9dff4;
        danger = dark ? 0xffff8a90 : 0xffc13247;
        frame = column();
        frame.setBackgroundColor(background);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(background));
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            getWindow().setNavigationBarContrastEnforced(false);
            getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
            getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
            frame.setOnApplyWindowInsetsListener((view,insets) -> {
                android.graphics.Insets edges = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                int ime=insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
                int buttons=insets.getInsets(android.view.WindowInsets.Type.tappableElement()
                        |android.view.WindowInsets.Type.displayCutout()).bottom;
                safeBottom=Math.max(0,buttons-ime);
                view.setPadding(edges.left,edges.top,edges.right,ime);
                layoutDock();
                return android.view.WindowInsets.CONSUMED;
            });
        } else {
            getWindow().setStatusBarColor(0xff7622c5);
            getWindow().setNavigationBarColor(android.os.Build.VERSION.SDK_INT>=27?surface:0xff140e20);
            if(!dark&&android.os.Build.VERSION.SDK_INT>=27)getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        if (android.os.Build.VERSION.SDK_INT >= 30 && !dark)
            frame.post(()->{if(frame.getWindowInsetsController()!=null) frame.getWindowInsetsController().setSystemBarsAppearance(24,24);});
        FrameLayout root=new FrameLayout(this);
        root.addView(frame,new FrameLayout.LayoutParams(-1,-1));
        setContentView(root);
        if(saved==null && (android.os.Build.VERSION.SDK_INT<26 || android.animation.ValueAnimator.areAnimatorsEnabled())){
            opening=true;
            LaunchView launch=new LaunchView(this);
            launch.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
                public void onViewAttachedToWindow(View v){}
                public void onViewDetachedFromWindow(View v){opening=false;}
            });
            root.addView(launch,new FrameLayout.LayoutParams(-1,-1));
        }
        page = column();
        frame.addView(page,fill());
        frame.requestApplyInsets();
    }

    void dock(View bottom){
        dock=bottom;dockBase=bottom.getPaddingBottom();
        bottom.setBackgroundColor(surface);
        bottom.setElevation(dp(3));
        page.addView(bottom);layoutDock();
    }
    private void layoutDock(){
        if(page==null)return;
        page.setPadding(0,0,0,dock==null?safeBottom:0);
        if(dock!=null)dock.setPadding(dock.getPaddingLeft(),dock.getPaddingTop(),dock.getPaddingRight(),dockBase+safeBottom);
    }
    void returnTo(Runnable action){returning=true;action.run();returning=false;}

    int dp(int value) { return Math.round(getResources().getDisplayMetrics().density*value); }
    LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }
    LinearLayout.LayoutParams stretch() { return new LinearLayout.LayoutParams(0,-2,1); }
    LinearLayout.LayoutParams fill() { return new LinearLayout.LayoutParams(-1,0,1); }

    void pad(View view,int x,int y) { view.setPadding(dp(x),dp(y),dp(x),dp(y)); }

    GradientDrawable rounded(int color,int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    TextView label(String value,int size,int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setLineSpacing(dp(3),1);
        return text;
    }

    Glyph icon(String name,int color,int size){return new Glyph(name,color,dp(size));}
    boolean destructive(String title){
        return title.startsWith("删除")||title.startsWith("清空")||title.equals("移除")||title.equals("停止");
    }
    RippleDrawable touch(GradientDrawable base){
        return new RippleDrawable(ColorStateList.valueOf(dark?0x44d197ff:0x29ab35ff),base,rounded(0xffffffff,16));
    }
    ColorStateList controlTint(){
        return new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{accent,muted});
    }
    void bounce(View view,float scale){
        android.animation.StateListAnimator states=new android.animation.StateListAnimator();
        for(boolean pressed:new boolean[]{true,false}){
            float squeeze=1-scale;
            android.animation.ObjectAnimator a=android.animation.ObjectAnimator.ofPropertyValuesHolder(view,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X,pressed?scale:1f),
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y,pressed?1-squeeze*1.65f:1f));
            a.setDuration(pressed?92:385);
            if(pressed)a.setInterpolator(ease);else a.setInterpolator(Motion::spring);
            states.addState(pressed?new int[]{android.R.attr.state_pressed}:new int[]{},a);
        }
        view.setStateListAnimator(states);
    }
    void styleField(EditText input){
        StateListDrawable field=new StateListDrawable();
        for(boolean focused:new boolean[]{true,false}){
            GradientDrawable box=rounded(focused?surface:background,16);
            box.setStroke(dp(focused?2:1),focused?accent:line);
            field.addState(focused?new int[]{android.R.attr.state_focused}:new int[]{},box);
        }
        field.setEnterFadeDuration(120);
        input.setBackground(field);
        input.setTextColor(ink);input.setHintTextColor(muted);
        input.setHighlightColor(0x50b44aff);
        pad(input,14,12);
    }

    Button button(String title, Runnable action) {
        Button button = new Button(this,null,android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setText(title);
        button.setTextColor(destructive(title)?danger:accent);
        button.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        button.setLetterSpacing(0);
        GradientDrawable base=rounded(soft,16);
        base.setStroke(dp(1),dark?0xff66348d:0xffe4ccff);
        button.setBackground(touch(base));
        bounce(button,.95f);
        button.setTextSize(15);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(48));
        pad(button,10,6);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    void primary(Button button) {
        GradientDrawable gradient=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xffa029f2,0xff7315dd});
        gradient.setCornerRadius(dp(16));
        button.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff),gradient,null));
        button.setTextColor(0xffffffff);
    }

    void tabButton(Button b,String symbol,boolean selected){
        int color=selected?accent:muted;
        b.setTextColor(color);
        b.setTextSize(12);
        b.setBackground(touch(rounded(0,22)));
        b.setCompoundDrawables(null,icon(symbol,color,23),null,null);
        b.setCompoundDrawablePadding(dp(2));
        b.setSelected(selected);
        if(selected && !opening){
            b.setTranslationY(dp(4));
            b.animate().translationY(0).setDuration(395).setInterpolator(Motion::spring).start();
        }
    }
    LinearLayout tabBar(int selected){
        int from=lastTab<0?selected:lastTab;
        lastTab=selected;
        LinearLayout bar=new LinearLayout(this){
            private final android.graphics.Paint pill=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private float progress=from==selected?1:0;
            private android.animation.ValueAnimator slide;
            @Override protected void onAttachedToWindow(){
                super.onAttachedToWindow();
                if(progress==1)return;
                slide=android.animation.ValueAnimator.ofFloat(0,1);
                slide.setDuration(390);
                slide.setInterpolator(null);
                slide.addUpdateListener(a->{progress=a.getAnimatedFraction();invalidate();});
                slide.start();
            }
            @Override protected void onDetachedFromWindow(){
                if(slide!=null)slide.cancel();
                super.onDetachedFromWindow();
            }
            @Override protected void onDraw(android.graphics.Canvas canvas){
                super.onDraw(canvas);
                if(getChildCount()<=Math.max(selected,from))return;
                View a=getChildAt(from),b=getChildAt(selected);
                float d=b.getLeft()-a.getLeft();
                float t=progress;
                float lead=Motion.smooth(t,0,.69f),tail=Motion.smooth(t,.13f,.83f);
                float nudge=Math.signum(d)*dp(4)*(Motion.spring(Math.max(0,t-.48f)/.52f)-Motion.smooth(t,.48f,.86f));
                float l=a.getLeft()+d*(d>0?tail:lead)+nudge;
                float r=a.getRight()+d*(d>0?lead:tail)+nudge;
                float inset=dp(5)*(lead-tail);
                pill.setColor(soft);
                canvas.drawRoundRect(l,b.getTop()+inset,r,b.getBottom()-inset,dp(24),dp(24),pill);
            }
        };
        bar.setWillNotDraw(false);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        return bar;
    }
    void toolButton(Button b,String name){
        b.setTextSize(14);
        pad(b,4,4);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if(name!=null && getResources().getConfiguration().screenWidthDp>=360){
            b.setCompoundDrawables(icon(Glyph.forItem(name),accent,17),null,null,null);
            b.setCompoundDrawablePadding(dp(4));
            pad(b,8,4);
        }
    }
    GradientDrawable bubble(boolean outgoing){
        GradientDrawable base=rounded(outgoing?soft:surface,18);
        float r=dp(18),s=dp(5);
        base.setCornerRadii(new float[]{r,r,r,r,outgoing?s:r,outgoing?s:r,outgoing?r:s,outgoing?r:s});
        return base;
    }
    void header(String title,Runnable back,String action,Runnable run) {
        boolean refresh=title.equals(previousTitle)&&scrolling!=null;
        restoreY=refresh?scrolling.getScrollY():0;
        previousTitle=title;scrolling=null;
        dock=null;layoutDock();
        page.removeAllViews();
        page.animate().cancel();
        refresh=refresh||opening;
        page.setAlpha(1f);
        page.setTranslationX(refresh?0:dp(returning?-24:back!=null?28:0));
        page.setTranslationY(refresh||back!=null?0:dp(8));
        if(!refresh)page.animate().translationX(0).translationY(0).setDuration(390).setInterpolator(Motion::spring).start();
        LinearLayout bar = row();
        pad(bar,8,6);
        bar.setBackgroundColor(surface);
        if (back != null){
            Button left=button("",()->returnTo(back));
            left.setContentDescription("返回");
            left.setBackground(touch(rounded(0,24)));
            left.setCompoundDrawables(icon("back",accent,24),null,null,null);
            pad(left,12,0);
            bar.addView(left,new LinearLayout.LayoutParams(dp(48),dp(48)));
        }
        TextView heading = label(title,back == null ? 25 : 19,ink);
        pad(heading,10,4);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setSingleLine(true);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(heading,stretch());
        if (run != null){
            Button right=button(action,run);
            if(back==null)primary(right);
            bar.addView(right);
        }
        page.addView(bar);
    }

    LinearLayout scroll() {
        ScrollView scroll = new ScrollView(this);
        scrolling=scroll;
        int offset=restoreY;
        if(offset>0)scroll.post(()->scroll.scrollTo(0,offset));
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setPadding(0,dp(10),0,dp(18));
        LinearLayout content = column();
        pad(content,16,4);
        scroll.addView(content);
        page.addView(scroll,fill());
        return content;
    }

    void card(LinearLayout parent,String title,String detail,Runnable action) {
        LinearLayout item=row();
        pad(item,16,14);
        GradientDrawable base=rounded(surface,18);
        base.setStroke(Math.max(1,dp(1)/2),line);
        item.setBackground(action!=null?touch(base):base);
        LinearLayout text=column();
        item.addView(text,stretch());
        TextView name=label(title,16,action!=null&&destructive(title)?danger:ink);
        name.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        text.addView(name);
        if(action!=null){
            ImageView arrow=new ImageView(this);
            arrow.setImageDrawable(icon("next",muted,18));
            arrow.setPadding(dp(10),0,0,0);
            item.addView(arrow);
            bounce(item,.986f);
        }
        if (!detail.isEmpty()) {
            TextView subtitle = label(detail,14,muted);
            subtitle.setMaxLines(4);
            subtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            subtitle.setPadding(0,dp(6),0,0);
            text.addView(subtitle);
        }
        if (action != null) item.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1,-2);
        layout.bottomMargin = dp(9);
        parent.addView(item,layout);
    }

    void switchRow(LinearLayout parent,String title,boolean enabled,Action<Boolean> changed){
        Switch control=new Switch(this);
        bounce(control,.985f);
        control.setText(title);
        control.setTextSize(15);control.setTextColor(ink);
        control.setSwitchPadding(dp(12));control.setMinHeight(dp(56));
        control.setChecked(enabled);control.setBackground(touch(rounded(surface,18)));pad(control,15,10);
        int[][] states={{android.R.attr.state_checked},{}};
        GradientDrawable thumb=rounded(0xffffffff,11);
        thumb.setSize(dp(22),dp(22));
        control.setThumbDrawable(new InsetDrawable(thumb,dp(3)));
        control.setThumbTintList(ColorStateList.valueOf(0xffffffff));
        GradientDrawable track=rounded(0xffffffff,15);
        track.setSize(dp(48),dp(28));
        control.setTrackDrawable(track);
        control.setSwitchMinWidth(dp(48));
        control.setSplitTrack(false);
        control.setTrackTintList(new ColorStateList(states,new int[]{0xffa333f6,dark?0xff69587b:0xffb5a5c4}));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(9);
        parent.addView(control,lp);
        control.setOnCheckedChangeListener((v,on)->{
            try{changed.run(on);}catch(Exception e){error(e.getMessage());}
        });
    }

    void meter(LinearLayout parent,String title,int value){
        LinearLayout item=column();pad(item,16,10);item.setBackground(rounded(surface,14));
        item.addView(label(title+"    "+value+" / 100",15,ink));
        ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
        item.addView(bar,new LinearLayout.LayoutParams(-1,dp(20)));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(9);
        parent.addView(item,lp);
        bar.post(()->bar.setProgress(Math.max(0,Math.min(value,100)),true));
    }

    EditText field(LinearLayout parent,String hint,String initial,int lines) {
        EditText editor = new EditText(this);
        editor.setTextSize(16);
        editor.setTextColor(ink);
        editor.setHintTextColor(muted);
        editor.setHint(hint);
        editor.setGravity(Gravity.TOP|Gravity.START);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | (lines>1 ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        editor.setMinLines(lines);
        editor.setText(initial);
        styleField(editor);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.bottomMargin = dp(8);
        parent.addView(editor,params);
        return editor;
    }

    void prompt(String title,String initial,boolean multiline,Action<String> apply) {
        LinearLayout body = column();
        pad(body,16,10);
        EditText editor = field(body,title,initial,multiline ? 4 : 1);
        editor.setMaxLines(12);
        if(multiline)editor.setOnTouchListener((v,event)->{
            int action=event.getActionMasked();
            boolean held=action==android.view.MotionEvent.ACTION_DOWN||action==android.view.MotionEvent.ACTION_MOVE;
            v.getParent().requestDisallowInterceptTouchEvent(held&&(v.canScrollVertically(1)||v.canScrollVertically(-1)));
            return false;
        });
        Sheet dialog = new Sheet(this).setTitle(title).setView(body)
                .setPositiveButton("确定",null).setNegativeButton("取消",null).show();
        dialog.positive().setOnClickListener(v -> {
            try { apply.run(editor.getText().toString()); dialog.dismiss(); }
            catch (Exception e) { editor.setError(e.getMessage()); }
        });
    }

    interface Action<T> { void run(T value) throws Exception; }

    void choose(String title,List<String> names,Action<Integer> action) {
        new Sheet(this).setTitle(title).setItems(names.toArray(new String[0]),(dialog,i) -> {
            try { action.run(i); } catch (Exception e) { error(e.getMessage()); }
        }).setNegativeButton("取消",null).show();
    }

    void confirm(String title,String message,Runnable action) {
        new Sheet(this).setTitle(title).setMessage(message)
                .setNegativeButton("取消",null).setPositiveButton("确定",(d,i) -> action.run()).show();
    }

    void copy(String text) {
        ClipboardManager clipboard = (ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("星陽之语",text));
        toast("已复制");
    }

    void toast(String message) { Toast.makeText(this,message,Toast.LENGTH_SHORT).show(); }
    void error(String message) {
        if (isFinishing() || isDestroyed()) return;
        new Sheet(this).setTitle("操作未完成").setMessage(message).setPositiveButton("关闭",null)
                .setNeutralButton("复制详情",(d,i)->copy(message)).show();
    }

    void hideKeyboard() {
        android.view.inputmethod.InputMethodManager manager =
                (android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
        manager.hideSoftInputFromWindow(page.getWindowToken(),0);
    }
}
