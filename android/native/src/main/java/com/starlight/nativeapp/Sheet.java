package com.starlight.nativeapp;

import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.*;
import android.widget.*;

/** Shared bottom panel. Only the body scrolls, so actions remain reachable. */
final class Sheet {
    private final Screen host;
    private final Dialog dialog;
    private final LinearLayout panel,footer;
    private final TextView heading;
    private final View handle;
    private View body;
    private Button positive;
    private float start;
    private float finger;
    private boolean cancelable=true;

    Sheet(Screen s){
        host=s;
        dialog=new Dialog(s,s.dark?android.R.style.Theme_Material_Dialog_NoActionBar:
                android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        dialog.setCanceledOnTouchOutside(true);
        Window w=dialog.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(0));
        w.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        w.setDimAmount(s.dark?.48f:.32f);
        w.setWindowAnimations(R.style.SheetMotion);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        panel=new LinearLayout(s){
            @Override protected void onMeasure(int width,int height){
                int cap=(int)(getResources().getDisplayMetrics().heightPixels*.87f);
                if(MeasureSpec.getMode(height)!=MeasureSpec.UNSPECIFIED)cap=Math.min(cap,MeasureSpec.getSize(height));
                super.onMeasure(width,MeasureSpec.makeMeasureSpec(cap,MeasureSpec.AT_MOST));
            }
        };
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(s.rounded(s.surface,24));
        s.pad(panel,8,0);
        LinearLayout top=s.column();
        handle=new View(s);
        handle.setBackground(s.rounded(s.dark?0xff725b8e:0xffd8c8e9,3));
        LinearLayout.LayoutParams grip=new LinearLayout.LayoutParams(s.dp(38),s.dp(4));
        grip.gravity=Gravity.CENTER_HORIZONTAL;grip.topMargin=s.dp(10);
        top.addView(handle,grip);
        heading=s.label("",19,s.ink);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setMaxLines(2);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        s.pad(heading,14,13);
        top.addView(heading);
        top.setOnTouchListener((v,e)->drag(e));
        panel.addView(top);
        footer=s.row();
        s.pad(footer,4,12);
    }

    private boolean drag(MotionEvent event){
        if(!cancelable)return false;
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                panel.animate().cancel();
                finger=event.getRawY();
                start=finger-panel.getTranslationY();
                break;
            case MotionEvent.ACTION_MOVE:
                float delta=event.getRawY()-start;
                float amount=(float)Math.tanh(delta/(float)Math.max(host.dp(84),panel.getHeight()*.38f));
                panel.setTranslationY(delta>0?delta:host.dp(9)*amount);
                panel.setScaleX(1-.028f*Math.abs(amount));
                panel.setScaleY(1-.045f*amount);
                break;
            case MotionEvent.ACTION_UP:
                float dy=event.getRawY()-finger;
                long time=Math.max(1,event.getEventTime()-event.getDownTime());
                if(panel.getTranslationY()>Math.min(host.dp(86),panel.getHeight()*.25f)
                        ||(dy>host.dp(26)&&dy/time>host.dp(1)*.85f)){
                    dialog.cancel();return true;
                }
                settle();break;
            case MotionEvent.ACTION_CANCEL:settle();break;
        }
        return true;
    }
    private void settle(){
        panel.animate().translationY(0).scaleX(1).scaleY(1).setDuration(395)
                .setInterpolator(Motion::spring).start();
    }
    Sheet setTitle(String text){heading.setText(text);dialog.setTitle(text);return this;}
    Sheet setCancelable(boolean flag){
        cancelable=flag;dialog.setCancelable(flag);handle.setVisibility(flag?View.VISIBLE:View.INVISIBLE);return this;
    }
    Sheet setMessage(String message){
        TextView text=host.label(message,16,host.ink);
        text.setTextIsSelectable(true);
        text.setLineSpacing(host.dp(4),1.08f);
        host.pad(text,14,6);
        return setView(text);
    }
    Sheet setView(View view){
        if(view instanceof ScrollView || view instanceof ListView)body=view;
        else{
            ScrollView scroll=new ScrollView(host);
            if(view instanceof EditText){host.styleField((EditText)view);host.pad(scroll,8,4);}
            scroll.addView(view);body=scroll;
        }
        return this;
    }
    Sheet setItems(String[] names,DialogInterface.OnClickListener click){
        return list(names,null,click,null);
    }
    Sheet setMultiChoiceItems(String[] names,boolean[] checked,DialogInterface.OnMultiChoiceClickListener listener){
        return list(names,checked,null,listener);
    }
    private Sheet list(String[] names,boolean[] checked,DialogInterface.OnClickListener click,
                       DialogInterface.OnMultiChoiceClickListener multi){
        ListView items=new ListView(host);
        items.setDivider(null);
        items.setSelector(new ColorDrawable(0));
        items.setAdapter(new BaseAdapter(){
            public int getCount(){return names.length;}
            public String getItem(int i){return names[i];}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                String name=names[i];
                if(checked!=null){
                    CheckBox box=old==null?new CheckBox(host):(CheckBox)old;
                    if(old==null)host.bounce(box,.98f);
                    box.setOnCheckedChangeListener(null);
                    box.setButtonTintList(host.controlTint());
                    box.setText(name);box.setTextSize(16);box.setTextColor(host.ink);
                    box.setChecked(checked[i]);box.setMinHeight(host.dp(54));
                    box.setBackground(host.touch(host.rounded(0,14)));
                    host.pad(box,12,6);
                    box.setOnCheckedChangeListener((v,on)->multi.onClick(dialog,i,on));
                    return box;
                }
                TextView label=old==null?host.label("",16,host.ink):(TextView)old;
                if(old==null)host.bounce(label,.98f);
                int tint=host.destructive(name)?host.danger:host.accent;
                label.setText(name);
                label.setTextColor(host.destructive(name)?tint:host.ink);
                label.setGravity(Gravity.CENTER_VERTICAL);
                label.setMinHeight(host.dp(54));
                label.setBackground(host.touch(host.rounded(0,14)));
                host.pad(label,14,10);
                String icon=Glyph.forItem(name);
                boolean plain=icon.equals("next");
                label.setCompoundDrawables(plain?null:host.icon(icon,tint,22),null,
                        host.icon("next",host.muted,16),null);
                label.setCompoundDrawablePadding(host.dp(15));
                return label;
            }
        });
        if(checked!=null)items.setItemsCanFocus(true);
        if(checked==null)items.setOnItemClickListener((p,v,i,id)->{
            dialog.dismiss();click.onClick(dialog,i);
        });
        return setView(items);
    }
    private Sheet action(String text,int which,DialogInterface.OnClickListener callback){
        Button b=host.button(text,()->{
            dialog.dismiss();
            if(callback!=null)callback.onClick(dialog,which);
        });
        if(which==DialogInterface.BUTTON_POSITIVE){
            positive=b;
            host.primary(b);
            if(host.destructive(heading.getText().toString()))b.setBackground(host.touch(host.rounded(0xffc13247,16)));
        }
        LinearLayout.LayoutParams lp=host.stretch();
        lp.setMargins(host.dp(4),0,host.dp(4),0);
        footer.addView(b,which==DialogInterface.BUTTON_POSITIVE?-1:0,lp);
        return this;
    }
    Sheet setPositiveButton(String text,DialogInterface.OnClickListener callback){return action(text,-1,callback);}
    Sheet setNegativeButton(String text,DialogInterface.OnClickListener callback){return action(text,-2,callback);}
    Sheet setNeutralButton(String text,DialogInterface.OnClickListener callback){return action(text,-3,callback);}
    Button positive(){return positive;}
    void dismiss(){dialog.dismiss();}
    Sheet show(){
        if(body!=null)panel.addView(body,new LinearLayout.LayoutParams(-1,-2,1));
        panel.addView(footer);
        FrameLayout inset=new FrameLayout(host){
            @Override protected void onMeasure(int width,int height){
                int available=MeasureSpec.getSize(width);
                int target=available>0?Math.min(host.dp(600),available):host.dp(600);
                super.onMeasure(MeasureSpec.makeMeasureSpec(target,MeasureSpec.EXACTLY),height);
            }
        };
        host.pad(inset,8,8);
        inset.addView(panel,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        dialog.setContentView(inset);
        Window w=dialog.getWindow();
        w.setLayout(WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.WRAP_CONTENT);
        panel.setScaleX(.95f);
        panel.setScaleY(.91f);
        panel.setTranslationY(host.dp(52));
        dialog.show();
        settle();
        return this;
    }
}
