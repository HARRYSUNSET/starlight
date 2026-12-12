package com.starlight.nativeapp;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;
import android.util.LruCache;
import java.io.*;

final class Artwork {
    private final LruCache<String,Bitmap> thumbnails=new LruCache<String,Bitmap>(8*1024*1024){
        @Override protected int sizeOf(String key,Bitmap bitmap){return bitmap.getByteCount();}
    };
    private static Bitmap decode(byte[] data,int size)throws IOException{
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,options);
        if(options.outWidth<=0||options.outHeight<=0)throw new IOException("无法读取图片");
        options.inJustDecodeBounds=false;
        options.inSampleSize=1;
        int longest=Math.max(options.outWidth,options.outHeight);
        while(longest/options.inSampleSize>size)options.inSampleSize*=2;
        Bitmap bitmap=BitmapFactory.decodeByteArray(data,0,data.length,options);
        if(bitmap==null)throw new IOException("图片解码失败");
        return bitmap;
    }
    static String read(ContentResolver resolver,Uri uri,int size)throws IOException{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        try(InputStream in=resolver.openInputStream(uri)){
            if(in==null)throw new IOException("无法打开图片");
            byte[] block=new byte[16384];
            int n;
            while((n=in.read(block))!=-1){
                if(data.size()+n>12*1024*1024)throw new IOException("请选择小于 12 MB 的图片");
                data.write(block,0,n);
            }
        }
        Bitmap bitmap=decode(data.toByteArray(),size);
        data.reset();
        if(!bitmap.compress(Bitmap.CompressFormat.JPEG,86,data))throw new IOException("图片压缩失败");
        return "data:image/jpeg;base64,"+Base64.encodeToString(data.toByteArray(),Base64.NO_WRAP);
    }
    synchronized Bitmap picture(String data,int size){
        if(!data.startsWith("data:image/")||data.length()>16000000)return null;
        String key=Integer.toString(size)+":"+data.length()+":"+data.hashCode();
        Bitmap cached=thumbnails.get(key);
        if(cached!=null)return cached;
        try{
            Bitmap bitmap=decode(Base64.decode(data.substring(data.indexOf(',')+1),Base64.DEFAULT),size);
            thumbnails.put(key,bitmap);
            return bitmap;
        }catch(Exception invalid){return null;}
    }
}
