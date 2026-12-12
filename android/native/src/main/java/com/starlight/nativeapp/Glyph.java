package com.starlight.nativeapp;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Small line icons on a 24-unit grid. */
final class Glyph extends Drawable {
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String icon;
    private final int size;

    Glyph(String icon,int tint,int size) {
        this.icon=icon;
        this.size=size;
        pen.setColor(tint);
        pen.setStrokeWidth(1.85f);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeJoin(Paint.Join.ROUND);
        setBounds(0,0,size,size);
    }

    static String forItem(String text){
        switch(text) {
            case "中断草稿": case "常用文本": case "章节": return "page";
            case "整理核心记忆": return "heart";
            case "提取剧情进展": return "graph";
            case "生成文风因子": case "润色最后一条回复": case "文风工坊": return "pen";
            case "构思下一步": case "生成场景旁白": case "自动构建下一章": return "spark";
            case "查看本轮设定": case "定位": return "search";
            case "导出正文 TXT": case "导出完整备份": return "export";
            case "补全世界书": case "世界书": return "book";
            case "生成人物设定": case "依次发言": return "person";
            case "添加旁白": return "chat";
            case "工具": return "grid";
            case "最新": return "down";
            default: return "next";
        }
    }

    private void lines(Canvas c,float... xy){
        Path path=new Path();
        path.moveTo(xy[0],xy[1]);
        for(int i=2;i<xy.length;i+=2)path.lineTo(xy[i],xy[i+1]);
        c.drawPath(path,pen);
    }
    @Override public void draw(Canvas c){
        Rect b=getBounds();
        c.save();
        c.translate(b.left,b.top);
        c.scale(b.width()/24f,b.height()/24f);
        switch(icon){
            case "back": lines(c,11,5,4,12,11,19);lines(c,4,12,21,12);break;
            case "down": lines(c,5,12,12,19,19,12);lines(c,12,4,12,19);break;
            case "person": c.drawCircle(12,8,4,pen);c.drawArc(4,15,20,27,185,170,false,pen);break;
            case "book": lines(c,12,6,8,4,2,4,2,18,8,18,12,20,16,18,22,18,22,4,16,4,12,6,12,20);break;
            case "chat": c.drawRoundRect(3,4,21,18,6,6,pen);lines(c,10,18,6,21,6,18);lines(c,8,10,16,10);lines(c,8,13,13,13);break;
            case "grid": for(int x:new int[]{3,14})for(int y:new int[]{3,14})c.drawRoundRect(x,y,x+7,y+7,2,2,pen);break;
            case "graph": lines(c,3,19,3,4);lines(c,3,19,21,19);lines(c,6,14,10,10,14,13,21,5);break;
            case "search": c.drawCircle(10,10,6.8f,pen);lines(c,15,15,21,21);break;
            case "spark": lines(c,10,3,12.5f,10,19,13,12.5f,15,10,22,7.5f,15,1,13,7.5f,10,10,3);lines(c,19,2,19,8);lines(c,16,5,22,5);break;
            case "page": c.drawRoundRect(5,3,19,21,3,3,pen);lines(c,9,9,15,9);lines(c,9,13,15,13);lines(c,9,17,12,17);break;
            case "export": lines(c,4,14,4,20,20,20,20,14);lines(c,12,15,12,3);lines(c,7,8,12,3,17,8);break;
            case "pen": lines(c,3,21,4,16,17,3,21,7,8,20,3,21);lines(c,14,6,18,10);break;
            case "heart":
                Path p=new Path();p.moveTo(12,21);p.cubicTo(-8,8,7,-1,12,7);p.cubicTo(17,-1,32,8,12,21);c.drawPath(p,pen);break;
            default: lines(c,10,6,16,12,10,18);
        }
        c.restore();
    }
    @Override public int getIntrinsicWidth(){return size;}
    @Override public int getIntrinsicHeight(){return size;}
    @Override public void setAlpha(int alpha){pen.setAlpha(alpha);invalidateSelf();}
    @Override public void setColorFilter(ColorFilter filter){pen.setColorFilter(filter);invalidateSelf();}
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
