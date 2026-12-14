package studio.framelut;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.Surface;
import java.util.Locale;
import java.util.function.Consumer;

/** Decode independent JPEGs concurrently. Only the short Surface write is serialized. */
final class MjpegPreview implements AutoCloseable {
    final int width,height,sample,workers;
    private final Surface surface;
    private final Consumer<String> failure;
    private final MjpegQueue queue=new MjpegQueue();
    private final Object drawing=new Object();
    private volatile boolean closed;
    private long lastPosted;
    private long first,last,firstBytes,received,bytes,decoded,decodeTime,posted,drawTime;
    private int invalid,badJpeg;

    MjpegPreview(Surface surface,int w,int h,boolean full,Consumer<String> failure){
        this.surface=surface;this.failure=failure;
        sample=w==3840&&h==2160&&!full?2:1;
        width=w/sample;height=h/sample;
        workers=h>=2160?3:h>=1080?2:1;
    }
    void start(){
        for(int i=0;i<workers&&!closed;i++)new Thread(this::decode,"FrameLUT-MJPEG-"+i).start();
    }
    byte[] submit(byte[] data,int length,long total,int errors){
        synchronized(this){
            last=System.nanoTime();
            if(received==0){first=last;firstBytes=total;}
            received++;bytes=total;invalid=errors;
        }
        return queue.offer(data,length);
    }
    // Average from the first complete frame. Count actual JPEGs, not USB reads.
    synchronized String stats(long updates){
        if(received<2||last<=first)return "";
        double seconds=(System.nanoTime()-first)*1e-9;
        double inputSeconds=(last-first)*1e-9;
        return String.format(Locale.ROOT,
            "USB %.1f fps · %.1f MB/s · 解码 %.1f fps (%.1f ms/帧) · 提交 %.1f fps (%.1f ms/帧) · 预览 %.1f fps",
            (received-1)/inputSeconds,(bytes-firstBytes)/1e6/inputSeconds,decoded/seconds,
            decodeTime/1e6/Math.max(1,decoded),posted/seconds,drawTime/1e6/Math.max(1,posted),updates/seconds)
            +(invalid+badJpeg==0?"":" · 异常包 "+invalid+" · 解码失败 "+badJpeg);
    }
    private void decode(){
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inMutable=true;
        opts.inSampleSize=sample;
        try{
            // Fix the allocation to the negotiated output size. Reuse it on
            // this worker only, after unlockCanvasAndPost has copied the pixels.
            opts.inBitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            while(!closed){
                MjpegQueue.Frame frame=queue.take();
                if(frame==null)break;
                long start=System.nanoTime();
                Bitmap image;
                try{
                    image=BitmapFactory.decodeByteArray(frame.data,0,frame.length,opts);
                }catch(IllegalArgumentException malformed){
                    image=null;
                }finally{queue.release(frame);}
                if(image==null||image.getWidth()!=width||image.getHeight()!=height){
                    synchronized(this){badJpeg++;}
                    continue;
                }
                long elapsed=System.nanoTime()-start;
                synchronized(this){decoded++;decodeTime+=elapsed;}
                synchronized(drawing){
                    // A faster worker may already have shown a newer image.
                    if(closed||frame.sequence<=lastPosted)continue;
                    start=System.nanoTime();
                    Canvas canvas=surface.lockCanvas(null);
                    try{
                        canvas.drawBitmap(image,null,new Rect(0,0,canvas.getWidth(),canvas.getHeight()),null);
                    }finally{surface.unlockCanvasAndPost(canvas);}
                    lastPosted=frame.sequence;
                    elapsed=System.nanoTime()-start;
                    synchronized(this){posted++;drawTime+=elapsed;}
                }
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(RuntimeException|OutOfMemoryError e){
            if(!closed)failure.accept("MJPEG 预览失败 · "+e.getClass().getSimpleName());
        }finally{if(opts.inBitmap!=null)opts.inBitmap.recycle();}
    }
    @Override public void close(){
        closed=true;
        queue.close();
    }
}
