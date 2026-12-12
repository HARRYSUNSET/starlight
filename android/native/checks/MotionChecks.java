package com.starlight.nativeapp;

public final class MotionChecks {
    private static void check(boolean ok,String name){
        if(!ok)throw new AssertionError(name);
        System.out.println("PASS "+name);
    }

    public static void main(String[] args){
        check(Motion.INTRO_MS>0&&Motion.INTRO_MS<1000,"intro duration");
        check(Motion.spring(0)==0&&Motion.spring(1)==1,"spring at rest");
        check(Motion.rise(0)==0&&Motion.rise(.58f)==1,"center before reveal finishes");
        check(Motion.wave(.5f)==0&&Motion.wave(1)==1,"ring reveal");
        check(Motion.fade(0)==1&&Motion.fade(.8f)==0,"logo fade");
        check(Motion.twist(.27f)>0&&Motion.twist(.38f)<0&&Motion.twist(.64f)==0,"damped rotation");
        float max=0,min=0,peak=0,wave=0,alpha=1;
        for(int i=0;i<=1000;i++){
            float t=i/1000f;
            if(Motion.wave(t)<wave||Motion.fade(t)>alpha)throw new AssertionError("non-monotonic reveal");
            wave=Motion.wave(t);
            alpha=Motion.fade(t);
            max=Math.max(max,Motion.squash(t));
            min=Math.min(min,Motion.squash(t));
            peak=Math.max(peak,Motion.spring(t));
        }
        check(max>.08f&&min<-.1f&&Math.abs(Motion.squash(1))<.001f,"squash, stretch and return");
        check(peak>1.1f&&peak<1.2f,"bounded overshoot");
    }
}
