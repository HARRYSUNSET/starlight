package com.starlight.nativeapp;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.*;
import java.util.UUID;

/** A single SAF directory. No document id can reach the live library or preferences. */
public final class MigrationProvider extends DocumentsProvider {
    private static final String ROOT="inbox";
    private static final String[] ROOTS={Root.COLUMN_ROOT_ID,Root.COLUMN_DOCUMENT_ID,Root.COLUMN_ICON,Root.COLUMN_TITLE,
        Root.COLUMN_FLAGS,Root.COLUMN_MIME_TYPES,Root.COLUMN_AVAILABLE_BYTES,Root.COLUMN_SUMMARY};
    private static final String[] DOCS={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,
        Document.COLUMN_FLAGS,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED};

    static File directory(Context context){
        File dir=new File(context.getFilesDir(),"inbox");
        if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())throw new IllegalStateException("无法创建迁移收件箱");
        return dir;
    }
    static boolean valid(String id){
        return id!=null && id.matches("Starlight-[0-9]+-[a-f0-9-]{36}\\.json");
    }
    private File file(String id)throws FileNotFoundException{
        if(ROOT.equals(id))return directory(getContext());
        if(!valid(id))throw new FileNotFoundException();
        File f=new File(directory(getContext()),id);
        if(!f.isFile())throw new FileNotFoundException();
        return f;
    }
    @Override public boolean onCreate(){return true;}
    @Override public Cursor queryRoots(String[] projection){
        MatrixCursor rows=new MatrixCursor(projection==null?ROOTS:projection);
        rows.newRow().add(Root.COLUMN_ROOT_ID,ROOT).add(Root.COLUMN_DOCUMENT_ID,ROOT)
            .add(Root.COLUMN_TITLE,"星陽迁移").add(Root.COLUMN_SUMMARY,"保存后到原生版「我的」接收")
            .add(Root.COLUMN_ICON,getContext().getApplicationInfo().icon)
            .add(Root.COLUMN_FLAGS,Root.FLAG_SUPPORTS_CREATE|Root.FLAG_LOCAL_ONLY)
            .add(Root.COLUMN_AVAILABLE_BYTES,directory(getContext()).getUsableSpace())
            .add(Root.COLUMN_MIME_TYPES,"application/json\ntext/plain\napplication/octet-stream");
        return rows;
    }
    private void row(MatrixCursor rows,File f){
        boolean dir=f.isDirectory();
        rows.newRow().add(Document.COLUMN_DOCUMENT_ID,dir?ROOT:f.getName())
            .add(Document.COLUMN_DISPLAY_NAME,dir?"星陽迁移":f.getName())
            .add(Document.COLUMN_MIME_TYPE,dir?Document.MIME_TYPE_DIR:"application/json")
            .add(Document.COLUMN_FLAGS,dir?Document.FLAG_DIR_SUPPORTS_CREATE:Document.FLAG_SUPPORTS_WRITE|Document.FLAG_SUPPORTS_DELETE)
            .add(Document.COLUMN_SIZE,dir?null:f.length()).add(Document.COLUMN_LAST_MODIFIED,f.lastModified());
    }
    @Override public Cursor queryDocument(String id,String[] projection)throws FileNotFoundException{
        MatrixCursor rows=new MatrixCursor(projection==null?DOCS:projection);
        row(rows,file(id));return rows;
    }
    @Override public Cursor queryChildDocuments(String id,String[] projection,String sort)throws FileNotFoundException{
        if(!ROOT.equals(id))throw new FileNotFoundException();
        MatrixCursor rows=new MatrixCursor(projection==null?DOCS:projection);
        File[] files=file(id).listFiles();
        if(files!=null)for(File f:files)if(valid(f.getName())&&f.isFile())row(rows,f);
        return rows;
    }
    @Override public String createDocument(String parent,String mime,String name)throws FileNotFoundException{
        if(!ROOT.equals(parent)||Document.MIME_TYPE_DIR.equals(mime))throw new FileNotFoundException();
        File f=new File(directory(getContext()),"Starlight-"+System.currentTimeMillis()+"-"+UUID.randomUUID()+".json");
        try{if(f.createNewFile())return f.getName();}catch(IOException e){throw new FileNotFoundException(e.getMessage());}
        throw new FileNotFoundException();
    }
    @Override public boolean isChildDocument(String parent,String child){return ROOT.equals(parent)&&valid(child);}
    @Override public ParcelFileDescriptor openDocument(String id,String mode,CancellationSignal cancel)throws FileNotFoundException{
        if(ROOT.equals(id))throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file(id),ParcelFileDescriptor.parseMode(mode));
    }
    @Override public void deleteDocument(String id)throws FileNotFoundException{
        if(ROOT.equals(id)||!file(id).delete())throw new FileNotFoundException();
    }
}
