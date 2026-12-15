package studio.framelut;

import android.graphics.*;
import java.io.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Standalone app_process test, outside the APK. Creates and removes its own JPEGs. */
public final class PhotoExportTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    private static void write(Bitmap image,File file)throws IOException{
        try(OutputStream out=new FileOutputStream(file)){
            check(image.compress(Bitmap.CompressFormat.JPEG,95,out));
        }
    }
    private static void source(File file,int w,int h)throws IOException{
        Bitmap image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        try{
            image.eraseColor(0xffc2553b);
            write(image,file);
        }finally{image.recycle();}
    }
    private static void checkPixel(int src,int actual,Look look,int amount){
        int[] table={src};
        look.apply(table,1);
        // The preview renderer blends a graded bitmap over its source with this paint alpha.
        Bitmap dst=Bitmap.createBitmap(1,1,Bitmap.Config.ARGB_8888);
        Bitmap top=Bitmap.createBitmap(1,1,Bitmap.Config.ARGB_8888);
        try{
            dst.eraseColor(src);top.eraseColor(table[0]);
            Paint paint=new Paint();paint.setAlpha((amount*255+50)/100);
            new Canvas(dst).drawBitmap(top,0,0,paint);
            int expected=dst.getPixel(0,0);
            for(int bit=0;bit<24;bit+=8)check(Math.abs(((expected>>bit)&255)-((actual>>bit)&255))<=1);
        }finally{dst.recycle();top.recycle();}
    }
    public static void main(String[] args)throws Exception{
        File work=new File("/data/local/tmp");
        File input=File.createTempFile("framelut-source-",".jpg",work);
        File output=File.createTempFile("framelut-result-",".jpg",work);
        try{
            source(input,3301,557);
            Bitmap preview=PhotoStore.load(input,PhotoStore.LONG_EDGE);
            check(preview.getWidth()==2560);preview.recycle();
            Look look=Look.preset(3);
            Bitmap original=PhotoStore.load(input,Integer.MAX_VALUE);
            int first=original.getPixel(0,0),last=original.getPixel(3300,556);
            original.recycle();
            for(int level:new int[]{0,37,100}){
                Bitmap image=PhotoStore.graded(input,Integer.MAX_VALUE,look,level,()->false);
                try{
                    check(image.getWidth()==3301&&image.getHeight()==557);
                    checkPixel(first,image.getPixel(0,0),look,level);
                    checkPixel(last,image.getPixel(3300,556),look,level);
                }finally{image.recycle();}
            }
            AtomicInteger calls=new AtomicInteger();
            try{
                PhotoStore.graded(input,Integer.MAX_VALUE,look,80,()->calls.incrementAndGet()>3);
                throw new AssertionError("cancelled export returned an image");
            }catch(InterruptedIOException expected){check(calls.get()==4);}
            source(input,7008,4672);
            Bitmap large=PhotoStore.graded(input,Integer.MAX_VALUE,Look.preset(1),37,()->false);
            try{write(large,output);}finally{large.recycle();}
            int[] size=PhotoStore.dimensions(output);
            check(size[0]==7008&&size[1]==4672);
            System.out.println("PASS: 2560 preview, 0/37/100% match Canvas, cancellation and 7008x4672 graded JPEG");
        }finally{input.delete();output.delete();}
    }
}
