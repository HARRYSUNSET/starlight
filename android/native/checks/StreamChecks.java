package com.starlight.nativeapp;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONArray;
import static com.starlight.nativeapp.Library.*;

/** Standalone JVM transport checks. A fake URL handler intercepts every HTTPS call. */
public class StreamChecks {
    static class Fake extends HttpURLConnection {
        final ByteArrayOutputStream request=new ByteArrayOutputStream();
        Fake(URL url){super(url);}
        public void disconnect(){}
        public boolean usingProxy(){return false;}
        public void connect(){}
        public int getResponseCode(){return code;}
        public InputStream getInputStream(){return new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));}
        public InputStream getErrorStream(){return getInputStream();}
        public String getHeaderField(String name){return "request-id";}
        public OutputStream getOutputStream(){return request;}
    }
    static Fake connection;
    static int code=200;
    static String data;
    static final String sample="not-a-real-key";
    static final String gemini="gemini-3.5-flash-lite";
    static final String chunk="data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"下雨🌧\"}]}}]}\r\n\r\n";
    static void check(boolean ok,String label){
        if(!ok)throw new AssertionError(label);
        System.out.println("PASS "+label);
    }
    static void fail(String reason, String retained)throws Exception{
        Generation g=new Generation();
        try{
            g.run(gemini,sample,json(),s->{});
            throw new AssertionError("expected "+reason);
        }catch(IOException ex){
            check(ex.getMessage().contains(reason)&&ex.getMessage().contains("request-id")&&
                !ex.getMessage().contains(sample)&&g.text().equals(retained),reason+" and retain draft");
        }
    }
    public static void main(String[] args)throws Exception{
        URL.setURLStreamHandlerFactory(protocol->new URLStreamHandler(){
            protected URLConnection openConnection(URL url){return connection=new Fake(url);}
        });
        for(String model:Generation.MODELS){
            boolean google=Generation.provider(model).equals("gemini");
            data=google?": keepalive\n\n"+chunk+"data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"了\"}]},\"finishReason\":\"STOP\"}]}"
                :"data: {\"choices\":[{\"delta\":{\"content\":\"下雨🌧\"}}]}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"了\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n";
            Generation g=new Generation();
            List<String> partial=new ArrayList<>();
            g.run(model,sample,Generation.request(model,"rules",new JSONArray().put(json("role","user","content","hello")),100,false),partial::add);
            check(g.text().equals("下雨🌧了")&&!partial.isEmpty()&&connection.request.toString("UTF-8").contains("rules")&&
                !connection.request.toString("UTF-8").contains(sample)&&!connection.getURL().toString().contains(sample),model+" stream");
        }
        data=chunk;fail("缺少结束标记","下雨🌧");
        data=chunk+"data: {\"error\":{\"code\":503,\"status\":\"UNAVAILABLE\",\"message\":\"busy\"}}\n\n";
        fail("503 UNAVAILABLE","下雨🌧");
        data=chunk+"data: {\"candidates\":[{\"finishReason\":\"PROHIBITED_CONTENT\"}]}\n\n";
        fail("PROHIBITED_CONTENT","下雨🌧");
        data=chunk+chunk;
        Generation stopped=new Generation();
        stopped.run(gemini,sample,json(),s->stopped.cancel());
        check(stopped.cancelled()&&stopped.text().equals("下雨🌧"),"user stop");
        code=429;data="rate limited "+sample;
        fail("429","");
    }
}
