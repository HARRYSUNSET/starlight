package com.starlight.nativeapp;

/** Normalized curves shared by launch, controls and drag release. */
final class Motion {
    static final int INTRO_MS=890;

    static float smooth(float t,float a,float b){
        float x=Math.max(0,Math.min(1,(t-a)/(b-a)));
        return x*x*(3-2*x);
    }

    // Unit step response of an underdamped spring, at rest at both endpoints.
    static float spring(float t){
        if(t<=0)return 0;
        if(t>=1)return 1;
        double angle=t*11;
        return (float)(1-Math.exp(-6.6*t)*(Math.cos(angle)+.6*Math.sin(angle))*(1-smooth(t,.76f,1)));
    }

    static float rise(float t){return spring(t/.57f);}
    static float twist(float t){
        float u=Math.max(0,t-.21f);
        return (float)(-10*(1-smooth(t,0,.23f))+13*Math.sin(u*29)*Math.exp(-6*u)*(1-smooth(t,.44f,.63f)));
    }
    static float wave(float t){return smooth(t,.52f,1);}
    static float fade(float t){return 1-smooth(t,.50f,.80f);}
    static float squash(float t){
        return -.16f*smooth(t,0,.09f)+.28f*smooth(t,.09f,.21f)
                -.17f*smooth(t,.21f,.31f)+.05f*smooth(t,.31f,.47f);
    }
}
