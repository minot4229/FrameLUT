package studio.framelut;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Android smoke test of the production assembler, decoder and Surface writer.
 * Paces synthetic JPEGs like a camera. No physical USB, display or LUT here. */
public class MjpegPipelineTest {
    static void test(int height,int fps,boolean full)throws Exception{
        int width=height*16/9;
        byte[] jpeg=MjpegBenchmark.jpeg(width,height);
        int sample=height==2160&&!full?2:1;
        HandlerThread drain=new HandlerThread("Test-preview");
        drain.start();
        AtomicReference<String> error=new AtomicReference<>();
        AtomicInteger shown=new AtomicInteger();
        try(ImageReader reader=ImageReader.newInstance(width/sample,height/sample,PixelFormat.RGBA_8888,3);
            MjpegPreview preview=new MjpegPreview(reader.getSurface(),width,height,full,error::set)){
            if(preview.width!=width/sample||preview.height!=height/sample)throw new AssertionError();
            reader.setOnImageAvailableListener(r->{
                try(Image image=r.acquireLatestImage()){
                    if(image!=null)shown.incrementAndGet();
                }
            },new Handler(drain.getLooper()));
            preview.start();
            int max=32768;
            SonyMjpeg.Frames frames=new SonyMjpeg.Frames(max);
            byte[] packet=new byte[max];
            ByteBuffer input=height==2160?ByteBuffer.allocateDirect(max):ByteBuffer.wrap(packet);
            packet[0]=12;
            long start=System.nanoTime(),bytes=0;
            for(int i=0;i<fps*3;i++){
                TimeUnit.NANOSECONDS.sleep(start+i*1000000000L/fps-System.nanoTime());
                int length=0;
                for(int p=0;p<jpeg.length;){
                    int n=Math.min(max-12,jpeg.length-p);
                    packet[1]=(byte)(0x8c|(i&1)|(p+n==jpeg.length?2:0));
                    System.arraycopy(jpeg,p,packet,12,n);p+=n;
                    bytes+=n+12;
                    if(input.isDirect()){
                        input.clear();input.put(packet,0,n+12);input.flip();
                    }
                    length=frames.read(input,n+12,max);
                }
                if(length!=jpeg.length||frames.invalid!=0)throw new AssertionError("JPEG reassembly");
                frames.jpeg=preview.submit(frames.jpeg,length,bytes,0);
            }
            TimeUnit.NANOSECONDS.sleep(start+3000000000L-System.nanoTime());
            double seconds=(System.nanoTime()-start)*1e-9;
            System.out.printf(Locale.ROOT,"%dp%d -> %dp %.1f fps  %s%n",height,fps,preview.height,
                shown.get()/seconds,preview.stats(shown.get()));
            preview.close();
            Thread.sleep(200);
            if(error.get()!=null||shown.get()==0)throw new AssertionError("Surface test failed: "+error.get());
        }finally{drain.quitSafely();drain.join();}
    }
    public static void main(String[] args)throws Exception{
        test(720,30,false);
        test(1080,60,false);
        test(2160,30,false);
        test(2160,30,true);
    }
}
