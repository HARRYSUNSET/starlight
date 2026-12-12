package com.starlight.nativeapp;

import android.animation.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.FrameLayout;

/** Draw over the live library. No bitmap snapshot or wait for database reads. */
final class LaunchView extends View {
    private final Paint fill=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path cover=new Path();
    private final Drawable logo;
    private final float unit;
    private final ValueAnimator clock=ValueAnimator.ofFloat(0,1);
    private float t;

    LaunchView(Screen host){
        super(host);
        setClickable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        unit=getResources().getDisplayMetrics().density;
        fill.setColor(host.background);
        rim.setStyle(Paint.Style.STROKE);
        rim.setColor(host.dark?0xffdf8eff:0xffa625fe);
        logo=host.getDrawable(R.drawable.starlight).mutate();
        int half=host.dp(44);
        logo.setBounds(-half,-half,half,half);
        clock.setDuration(Motion.INTRO_MS);
        clock.setInterpolator(null);
        clock.addUpdateListener(a->{t=a.getAnimatedFraction();invalidate();});
        clock.addListener(new AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(Animator a){
                if(getParent() instanceof FrameLayout)((FrameLayout)getParent()).removeView(LaunchView.this);
            }
        });
    }

    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        postOnAnimation(begin);
    }
    private final Runnable begin=()->{if(isAttachedToWindow())clock.start();};

    @Override protected void onDetachedFromWindow(){
        removeCallbacks(begin);
        clock.removeAllListeners();
        clock.cancel();
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas){
        float x=getWidth()*.5f,y=getHeight()*.5f;
        float rise=Motion.rise(t),wave=Motion.wave(t),alpha=Motion.fade(t);
        float cy=y+Math.min(132*unit,y*.57f)*(1-rise);
        float size=.54f+.46f*rise;
        float stretch=Motion.squash(t);
        float radius=49*unit*size;
        if(wave>0){
            radius+=wave*((float)Math.hypot(x,y)+unit*6-radius);
            cover.rewind();
            cover.setFillType(Path.FillType.EVEN_ODD);
            cover.addRect(0,0,getWidth(),getHeight(),Path.Direction.CW);
            cover.addCircle(x,cy,radius,Path.Direction.CW);
            canvas.drawPath(cover,fill);
        }else canvas.drawPaint(fill);
        float appear=Motion.smooth(t,0,.095f);
        canvas.save();
        canvas.translate(x,cy);
        canvas.scale(1+stretch,1-stretch);
        rim.setStrokeWidth(unit*(2.4f-wave));
        rim.setAlpha((int)(255*appear*(1-wave)));
        canvas.drawCircle(0,0,radius,rim);
        if(alpha>0){
            canvas.rotate(Motion.twist(t));
            float s=size*(1+.22f*(1-alpha));
            canvas.scale(s,s);
            logo.setAlpha((int)(255*alpha*appear));
            logo.draw(canvas);
        }
        canvas.restore();
    }
}
