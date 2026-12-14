package studio.framelut;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import java.io.ByteArrayOutputStream;
import java.util.Locale;
import java.util.concurrent.*;

/** Standalone Android test. Synthetic inputs only, no storage or device access. */
public class MjpegBenchmark {
    static byte[] jpeg(int w,int h){
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        int[] row=new int[w];
        int seed=123;
        for(int y=0;y<h;y++){
            for(int x=0;x<w;x++){
                seed=seed*1664525+1013904223;
                int n=24+(seed>>>26);
                row[x]=0xff000000|((n+(x%156))<<16)|((n+(y%156))<<8)|(n+((x+y)%156));
            }
            b.setPixels(row,0,w,0,y,w,1);
        }
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        if(!b.compress(Bitmap.CompressFormat.JPEG,82,out))throw new AssertionError();
        b.recycle();
        return out.toByteArray();
    }
    static void bench(byte[] jpeg,int count,int sample,boolean reuse)throws Exception{
        ExecutorService pool=Executors.newFixedThreadPool(count);
        CountDownLatch ready=new CountDownLatch(count),start=new CountDownLatch(1);
        java.util.List<Future<Integer>> jobs=new java.util.ArrayList<>();
        try{
            for(int n=0;n<count;n++)jobs.add(pool.submit(()->{
                BitmapFactory.Options opt=new BitmapFactory.Options();
                opt.inMutable=reuse;opt.inSampleSize=sample;
                ready.countDown();start.await();
                int decoded=0;
                long end=System.nanoTime()+1100000000L;
                while(System.nanoTime()<end){
                    if(!reuse){
                        opt.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,opt);
                        opt.inJustDecodeBounds=false;
                    }
                    Bitmap b=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,opt);
                    if(b==null)throw new AssertionError();
                    if(reuse)opt.inBitmap=b;else b.recycle();
                    decoded++;
                }
                if(opt.inBitmap!=null)opt.inBitmap.recycle();
                return decoded;
            }));
            ready.await();
            long t=System.nanoTime();start.countDown();
            int frames=0;
            for(Future<Integer> job:jobs)frames+=job.get();
            double secs=(System.nanoTime()-t)*1e-9;
            System.out.printf(Locale.ROOT,"workers=%d sample=%d reuse=%b decode=%.1f fps per worker=%.1f ms%n",
                    count,sample,reuse,frames/secs,secs*1000*count/frames);
        }finally{pool.shutdownNow();}
    }
    public static void main(String[] args)throws Exception{
        try{
            int jpegCodecs=0;
            for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()){
                if(info.isEncoder())continue;
                for(String type:info.getSupportedTypes())if(type.contains("jpeg")){
                    jpegCodecs++;System.out.println(info.getName()+" "+type);
                }
            }
            System.out.println("JPEG codecs advertised: "+jpegCodecs);
        }catch(RuntimeException e){System.out.println("Codec enumeration unavailable");}
        for(int h:new int[]{720,1080,2160}){
            int w=h*16/9;
            byte[] data=jpeg(w,h);
            System.out.println(w+"x"+h+" jpeg bytes="+data.length);
            bench(data,1,1,false);
            bench(data,1,1,true);
            if(h>=1080){
                bench(data,2,h==2160?2:1,true);
                bench(data,3,h==2160?2:1,true);
                bench(data,2,h==2160?4:2,true);
            }
        }
    }
}
