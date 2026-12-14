package studio.framelut;

import android.hardware.usb.*;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.TimeoutException;

/** A7M5 bulk MJPEG input. Does not open audio, PTP or storage interfaces. */
final class SonyUvc {
    interface Sink {
        boolean stopped();
        void diagnostic(String stage);
        MjpegPreview preview(int width,int height,int fps);
    }
    private final UsbInterface stream;
    private final UsbEndpoint in;
    private SonyUvc(UsbInterface stream,UsbEndpoint in){this.stream=stream;this.in=in;}

    static SonyUvc find(UsbDevice device){
        if(device.getVendorId()!=0x054c||device.getProductId()!=0x0f51)return null;
        for(int i=0;i<device.getInterfaceCount();i++){
            UsbInterface it=device.getInterface(i);
            if(it.getInterfaceClass()!=UsbConstants.USB_CLASS_VIDEO||it.getInterfaceSubclass()!=2||
                    it.getAlternateSetting()!=0)continue;
            for(int j=0;j<it.getEndpointCount();j++){
                UsbEndpoint ep=it.getEndpoint(j);
                if(ep.getType()==UsbConstants.USB_ENDPOINT_XFER_BULK&&ep.getDirection()==UsbConstants.USB_DIR_IN)
                    return new SonyUvc(it,ep);
            }
        }
        return null;
    }

    // All transfers and cleanup run on one worker. Closing the preview sets
    // stopped(); the worker leaves on its next bounded read.
    void watch(UsbManager usb,UsbDevice device,int target,Sink sink)throws IOException{
        sink.diagnostic("A7M5 直读 · 接口 "+stream.getId()+" · 包长 "+in.getMaxPacketSize());
        UsbDeviceConnection c=usb.openDevice(device);
        if(c==null)throw new IOException("无法打开索尼视频设备，请检查 USB 授权");
        try{
            SonyMjpeg.Mode mode=SonyMjpeg.select(c.getRawDescriptors(),stream.getId(),target);
            if(mode==null)throw new IOException("机身未报告可用的 MJPEG 规格");
            if(sink.stopped())return;
            if(!c.claimInterface(stream,true))throw new IOException("视频接口被占用，请关闭其他监看应用");
            boolean started=false;
            try{
                byte[] reply=SonyMjpeg.negotiate(mode,(request,selector,data)->{
                    if(sink.stopped())return -1;
                    return c.controlTransfer((request&0x80)|0x21,request,selector<<8,stream.getId(),
                        data,data.length,1000);
                });
                started=true;
                long max=SonyMjpeg.payload(reply);
                sink.diagnostic("UVC 已提交 · 控制块 "+reply.length+" · 载荷 "+max);
                try(MjpegPreview preview=sink.preview(mode.width,mode.height,SonyMjpeg.fps(reply,mode))){
                    if(sink.stopped())return;
                    preview.start();
                    boolean fast=mode.height==2160&&max==QueuedReads.PAYLOAD&&in.getMaxPacketSize()==1024;
                    read(c,new SonyMjpeg.Frames(max),sink,preview,fast);
                }
            }finally{
                // End the bulk stream with CLEAR_FEATURE(ENDPOINT_HALT), the
                // same video-endpoint-only termination used by Linux uvcvideo.
                try{if(started)c.controlTransfer(0x02,1,0,in.getAddress(),null,0,350);}
                finally{c.releaseInterface(stream);}
            }
        }finally{c.close();}
    }
    // One request per negotiated SuperSpeed payload. Other transfers remain
    // in flight while the reader copies this one's JPEG bytes to the assembler.
    private static final class QueuedReads implements AutoCloseable {
        static final int PAYLOAD=32768;
        private final UsbRequest[] requests=new UsbRequest[8];
        private final UsbDeviceConnection connection;
        private UsbRequest current;
        private int pending;
        QueuedReads(UsbDeviceConnection c){connection=c;}
        private void submit(UsbRequest r)throws IOException{
            ByteBuffer data=(ByteBuffer)r.getClientData();
            data.clear();
            if(!r.queue(data))throw new IOException("USB 排队失败");
            pending++;
        }
        void start(UsbEndpoint ep)throws IOException{
            for(int i=0;i<requests.length;i++){
                UsbRequest r=new UsbRequest();
                if(!r.initialize(connection,ep))throw new IOException("USB 请求初始化失败");
                requests[i]=r;
                r.setClientData(ByteBuffer.allocateDirect(PAYLOAD));
                submit(r);
            }
        }
        ByteBuffer next()throws IOException,TimeoutException{
            if(current!=null)submit(current);
            current=null;
            current=connection.requestWait(750);
            if(current==null)throw new IOException("USB 请求中断");
            pending--;
            ByteBuffer data=(ByteBuffer)current.getClientData();
            data.flip();
            return data;
        }
        @Override public void close(){
            // Reap cancelled requests before releasing their native buffers.
            try{
                for(UsbRequest r:requests)if(r!=null&&r!=current)r.cancel();
                while(pending>0&&connection.requestWait(100)!=null)pending--;
            }catch(TimeoutException|RuntimeException ignored){
                // On detach the connection may already be gone.
            }finally{
                for(UsbRequest r:requests)if(r!=null)r.close();
            }
        }
    }
    private void read(UsbDeviceConnection c,SonyMjpeg.Frames frames,Sink sink,MjpegPreview preview,boolean fast)throws IOException{
        ByteBuffer chunk=ByteBuffer.allocate(16384);
        long last=SystemClock.elapsedRealtime(),bytes=0;
        boolean gotFrame=false;
        int errors=0;
        QueuedReads queue=fast?new QueuedReads(c):null;
        try{
          while(!sink.stopped()){
            ByteBuffer data;
            int requested,count;
            if(queue!=null){
                try{
                    if(queue.current==null){
                        queue.start(in);
                        sink.diagnostic("4K 连续读取 · "+queue.requests.length+" × "+QueuedReads.PAYLOAD);
                    }
                    data=queue.next();
                    count=data.remaining();requested=QueuedReads.PAYLOAD;
                    if(SystemClock.elapsedRealtime()-last>2000)throw new IOException("连续读取未成帧");
                }catch(IOException|TimeoutException|RuntimeException e){
                    queue.close();
                    boolean drained=queue.pending==0;
                    queue=null;
                    if(sink.stopped())return;
                    if(!drained)throw new IOException("USB 视频连接已中断 · 已读 "+bytes+" 字节");
                    sink.diagnostic("切回分段读取 · "+e.getClass().getSimpleName());
                    frames.reset();last=SystemClock.elapsedRealtime();
                    continue;
                }
            }else{
                data=chunk;
                requested=frames.request(chunk.capacity());
                count=c.bulkTransfer(in,chunk.array(),requested,1000);
            }
            if(sink.stopped())return;
            if(count<0){
                frames.reset();
                if(++errors>=3)throw new IOException("视频读取失败 "+count+" · 已读 "+bytes+" 字节");
            }else{
                if(count>0){
                    if(bytes==0)sink.diagnostic("收到 USB 视频数据 · 首包 "+count+" 字节");
                    bytes+=count;errors=0;
                }
                int length=frames.read(data,count,requested);
                if(length>0){
                    if(!gotFrame){sink.diagnostic("已拼出完整 MJPEG 帧");gotFrame=true;}
                    last=SystemClock.elapsedRealtime();
                    frames.jpeg=preview.submit(frames.jpeg,length,bytes,frames.invalid);
                }
            }
            if(SystemClock.elapsedRealtime()-last>5000)
                throw new IOException("视频未成帧 · 已读 "+bytes+" 字节 · 异常包 "+frames.invalid);
          }
        }finally{if(queue!=null)queue.close();}
    }
}
