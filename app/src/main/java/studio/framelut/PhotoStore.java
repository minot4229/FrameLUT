package studio.framelut;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

final class PhotoStore {
    static final int MAX_COUNT=48;
    static final long MAX_BYTES=512L*1024*1024;
    static final int LONG_EDGE=2560;
    static final AtomicLong counter=new AtomicLong();
    static File folder(Context c){
        File dir=new File(c.getFilesDir(),"recent");
        dir.mkdirs();
        return dir;
    }
    static int[] dimensions(File src)throws IOException{
        BitmapFactory.Options opt=new BitmapFactory.Options();
        opt.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(src.toString(),opt);
        if(opt.outWidth<1||opt.outHeight<1||((long)opt.outHeight*opt.outWidth)>110_000_000L)
            throw new IOException("照片尺寸不受支持");
        return new int[]{opt.outWidth,opt.outHeight};
    }
    static File[] history(File dir){
        File[] files=dir.listFiles((d,name)->name.matches("[0-9]{13,}_.*"));
        if(files==null)return new File[0];
        Arrays.sort(files,(a,b)->b.getName().compareTo(a.getName()));
        return files;
    }
    static String label(File file){return file.getName().substring(file.getName().indexOf('_')+1);}
    static void cleanParts(File dir){
        File[] parts=dir.listFiles((d,name)->name.endsWith(".part"));
        if(parts!=null)for(File f:parts)if(f.lastModified()<System.currentTimeMillis()-3600000)f.delete();
    }
    static synchronized File publish(File temp,String name)throws IOException{
        dimensions(temp);
        long now=Math.max(System.currentTimeMillis(),counter.get()+1);
        File dir=temp.getParentFile();
        File[] files=history(dir);
        if(files.length>0){
            try{now=Math.max(now,Long.parseLong(files[0].getName().split("_",2)[0])+1);}
            catch(NumberFormatException ignored){}
        }
        counter.set(now);
        File dst=new File(dir,now+"_"+PhotoFtp.leaf(name));
        if(!temp.renameTo(dst))throw new IOException("无法写入预览缓存");
        long bytes=dst.length();
        int count=1;
        for(File older:files){
            bytes+=older.length();
            if(++count>MAX_COUNT||bytes>MAX_BYTES)older.delete();
        }
        return dst;
    }
    static Bitmap load(File file,int max)throws IOException{
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file),(decoder,info,source)->{
            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
            if((long)w*h>110_000_000L)throw new IllegalArgumentException("照片尺寸过大");
            double ratio=Math.min(1,max/(double)Math.max(w,h));
            decoder.setTargetSize(Math.max(1,(int)Math.round(w*ratio)),Math.max(1,(int)Math.round(h*ratio)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
        });
    }
    static void copy(InputStream source,File out,long limit)throws IOException{
        if(source==null)throw new IOException("文件不可读");
        try(InputStream in=source;FileOutputStream os=new FileOutputStream(out)){
            byte[] buf=new byte[65536];
            long total=0;
            for(int n;(n=in.read(buf))!=-1;){
                total+=n;
                if(total>limit)throw new IOException("文件超过大小限制");
                os.write(buf,0,n);
            }
        }
    }
    static Bitmap render(Bitmap src,Look look,java.util.function.BooleanSupplier stop){
        if(look==Look.ORIGINAL)return src;
        int w=src.getWidth(),h=src.getHeight();
        Bitmap out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        int[] chunk=new int[w*32];
        for(int row=0;row<h;row+=32){
            if(stop.getAsBoolean()){out.recycle();return null;}
            int n=Math.min(32,h-row);
            src.getPixels(chunk,0,w,0,row,w,n);
            look.apply(chunk,w*n);
            out.setPixels(chunk,0,w,0,row,w,n);
        }
        return out;
    }
}
