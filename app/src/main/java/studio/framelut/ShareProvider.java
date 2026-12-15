package studio.framelut;

import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.UUID;
import java.util.regex.Pattern;

/** Only completed share JPEGs have grantable URIs. No access to originals, LUTs or picks. */
public final class ShareProvider extends ContentProvider {
    static final String MIME="image/jpeg";
    private static final Pattern NAME=Pattern.compile("FrameLUT_[0-9a-f]{32}\\.jpg");
    private static final String[] COLUMNS={OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
    private static File root(Context c){return new File(c.getCacheDir(),"share");}

    static File create(Context c)throws IOException{
        File dir=root(c);
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("无法创建分享缓存");
        File file=new File(dir,"FrameLUT_"+UUID.randomUUID().toString().replace("-","")+".jpg");
        if(!file.createNewFile())throw new IOException("无法创建分享文件");
        return file;
    }
    static void purge(Context c){
        File[] files=root(c).listFiles();
        if(files==null)return;
        long cutoff=System.currentTimeMillis()-24*60*60*1000L;
        for(File f:files)if(NAME.matcher(f.getName()).matches()&&f.lastModified()<cutoff)f.delete();
    }
    static Uri uri(Context c,File file){
        return new Uri.Builder().scheme("content").authority(c.getPackageName()+".share")
                .appendPath(file.getName()).build();
    }
    private File resolve(Uri uri){
        String name=uri.getLastPathSegment();
        if(name==null||!NAME.matcher(name).matches())throw new IllegalArgumentException("无效的分享文件");
        File file=new File(root(getContext()),name);
        if(!uri(getContext(),file).equals(uri))throw new IllegalArgumentException("无效的分享路径");
        return file;
    }
    @Override public boolean onCreate(){return true;}
    @Override public String getType(Uri uri){resolve(uri);return MIME;}
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!"r".equals(mode))throw new FileNotFoundException("仅支持读取");
        return ParcelFileDescriptor.open(resolve(uri),ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){
        File file=resolve(uri);
        String[] cols=projection==null?COLUMNS:projection;
        MatrixCursor cursor=new MatrixCursor(cols,1);
        if(file.isFile()){
            MatrixCursor.RowBuilder row=cursor.newRow();
            for(String col:cols){
                if(OpenableColumns.DISPLAY_NAME.equals(col))row.add(file.getName());
                else if(OpenableColumns.SIZE.equals(col))row.add(file.length());
                else row.add(null);
            }
        }
        return cursor;
    }
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException();}
}
