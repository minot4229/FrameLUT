package studio.framelut;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Sony Remote to host + card. A successful GetObject consumes one queued image.
 * Never probe the capture handle until the camera reports a ready object. */
final class SonyHost {
    static final int PROPERTY=0x9251,DESTINATION=0xd222,READY=0xd215,QUALITY=0xd26a;
    static final int BOTH=0x11,CARD=0x10,HOST=1;
    static final int CAPTURE=0xffffc001;
    private static final int OK=0x2001,LIMIT=64*1024*1024;
    private final PtpTransport wire;
    private final SonyPhotos.Sink sink;
    private final SonyLive live;
    private static final String IDLE="机身直传已就绪 · 目的地＋拍摄装置";
    private String lastStatus;
    private void status(String text){
        if(!text.equals(lastStatus)){lastStatus=text;sink.status(text);}
    }

    SonyHost(PtpTransport wire,SonyPhotos.Sink sink,SonyLive live){
        this.wire=wire;this.sink=sink;this.live=live;
    }
    // Single Sony extended UINT16 property: code, type, flags, default, current, form.
    static int value(int property,int code,byte[] data){
        if(code!=OK||data.length<11)return -1;
        ByteBuffer b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if((b.getShort(0)&65535)!=property||b.getShort(2)!=4)return -1;
        return b.getShort(8)&65535;
    }
    private static boolean busy(int code){
        return code==0x2019||code==0x2009||code==0x200f;
    }
    static final class ImageInfo {
        final int size;
        final String name;
        ImageInfo(byte[] data)throws IOException{
            if(data.length<53)throw new IOException("直传照片信息不完整");
            ByteBuffer b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int format=b.getShort(4)&65535;
            long length=b.getInt(8)&0xffffffffL;
            int chars=data[52]&255;
            if(53+2*chars>data.length)throw new IOException("直传照片名称不完整");
            String file=PhotoFtp.leaf(new String(data,53,2*chars,StandardCharsets.UTF_16LE).trim());
            String ext=file.toLowerCase(Locale.ROOT);
            if(format!=0x3801&&!ext.endsWith(".jpg")&&!ext.endsWith(".jpeg"))
                throw new IOException("机身推送的格式不是 JPEG，请拍 JPEG 或将「RAW+J 保存影像」改为「仅 JPEG」后重连");
            if(length>LIMIT&&length!=0xffffffffL)throw new IOException("直传照片超过 64 MB，请降低 JPEG 大小");
            size=length==0xffffffffL?0:(int)length;
            name=file.isEmpty()?"Camera.JPG":file;
        }
    }
    // All three operations run on the same thread as live view. On BUSY,
    // recheck the flag on the next poll instead of replaying the object read.
    private boolean receive()throws IOException{
        PtpWire.Result prop=wire.request(PROPERTY,null,65536,READY);
        if(busy(prop.code)||sink.stopped())return false;
        int state=value(READY,prop.code,prop.data);
        if(state<0)throw new IOException("机身没有返回直传队列状态，请改用「仅拍摄装置」读卡收图");
        if((state&0x8000)==0)return false;
        PtpWire.Result info=wire.request(0x1008,null,65536,CAPTURE);
        if(busy(info.code)||sink.stopped())return false;
        if(info.code!=OK)throw new IOException("读取直传照片信息失败 ("+Integer.toHexString(info.code)+")");
        ImageInfo image=new ImageInfo(info.data);
        if(sink.stopped())return false;
        status("正在接收机身直传 JPEG");
        PtpWire.Result shot=wire.request(0x1009,null,LIMIT,CAPTURE);
        if(busy(shot.code))return false;
        if(shot.code!=OK)throw new IOException("机身直传照片失败 ("+Integer.toHexString(shot.code)+")");
        if(image.size!=0&&image.size!=shot.data.length)throw new IOException("直传照片长度与机身声明不符，请保留卡内原片");
        SonyPhotos.verifyJpeg(shot.data);
        sink.received(image.name,shot.data);
        return true;
    }
    void watch()throws IOException,InterruptedException{
        long next=System.nanoTime();
        while(!sink.stopped()){
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            if(System.nanoTime()-next>=0){
                boolean received=receive();
                if(sink.stopped())break;
                status(IDLE);
                next=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(received?10:110);
            }
            live.tick();
        }
    }
}
